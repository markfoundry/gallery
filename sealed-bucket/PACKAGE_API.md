# The cloud package's API, as its sources declare it

Made by `python3 -I -B tools/package-api/package_api.py --write` from the main sources of `kotlin/core/` and `kotlin/transport-jdk/`: do not
edit it by hand (`--check` fails when it is out of date). It records what is public now, so that the host facade (split step 8) is
designed from facts. It is not that design.

- **What a host may call**: every declaration that is public all the way out and does not carry `@SealedBucketInternal`.
- **Held back**: public declarations marked `@SealedBucketInternal`. They are public only so that the package's other module, its
  tests and its fixtures can use them; a host app cannot opt in (`OptInGuardTest`).
- Left out: `internal`, `private` and `protected` declarations, anything inside a function body, and overrides (the declaration they
  override is listed where it is the package's). A constructor row is one a host can call; a property row of a class with a
  constructor list is one of its `val`/`var` parameters, and a property row shows its type only. A string in a signature reads `"..."`.

1375 declarations a host may call (1348 in `kotlin/core`, 27 in `kotlin/transport-jdk`); 657 held back.

## What a host may call

| file | declaration | kind | signature, or a property's type |
|---|---|---|---|
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress` | data class | `class BackupProgress(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress()` | constructor | `BackupProgress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long, val current: String, val bytesSkipped: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.done` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.total` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.bytesDone` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.bytesTotal` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.current` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.bytesSkipped` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl` | class | `class BackupControl(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl()` | constructor | `BackupControl(val stop: () -> Boolean = { false }, val progress: (BackupProgress) -> Unit = {}, val hold: () -> Boolean = { false }, val between: () -> Boole...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.stop` | val | `() -> Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.progress` | val | `(BackupProgress) -> Unit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.hold` | val | `() -> Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.between` | val | `() -> Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.pausedFor` | val | `() -> PauseKind?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.notes` | val | `BackupRunNotes` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.uploadsAllowed` | val | `() -> Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.urgentPause` | val | `() -> PauseKind?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.bigUploadsAllowed` | val | `() -> Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.listRead` | val | `(Long) -> Unit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd` | sealed interface | `interface BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Complete` | data object | `object Complete : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Stopped` | data object | `object Stopped : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused` | data class | `class Refused(...) : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused()` | constructor | `Refused(val needed: Long, val free: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused.needed` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused.free` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.DriveFull` | data object | `object DriveFull : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Unavailable` | data object | `object Unavailable : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.NoAccess` | data object | `object NoAccess : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Held` | data object | `object Held : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.PhoneFull` | data object | `object PhoneFull : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.ReadOnly` | data object | `object ReadOnly : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.NoLibraryAccess` | data object | `object NoLibraryAccess : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Cloud` | data class | `class Cloud(...) : BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Cloud()` | constructor | `Cloud(val why: com.markfoundry.sealedbucket.backup.cloud.CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Cloud.why` | val | `com.markfoundry.sealedbucket.backup.cloud.CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult` | data class | `class BackupResult(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult()` | constructor | `BackupResult(val end: BackupEnd, val copied: Int, val alreadyThere: Int, val failed: Int, val bytes: Long, val remaining: Int, val skipped: Int = 0, val lost...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.end` | val | `BackupEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.copied` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.alreadyThere` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.failed` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.bytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.remaining` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.skipped` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.lost` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.damaged` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.duplicates` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.duplicateBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.removed` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEngine` | class | `class BackupEngine(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEngine()` | constructor | `BackupEngine(private val target: BackupTarget, private val ledger: BackupLedger, private val reader: SourceReader, private val arrangement: BackupArrangement...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEngine.run` | fun | `fun run(sources: List<BackupSource>, control: BackupControl = BackupControl()): BackupResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish` | data class | `class BackupFinish(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish()` | constructor | `BackupFinish(val result: BackupResult, val atMs: Long, val freeAtEnd: Long? = null, val seen: Boolean = false, val target: String = "")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.result` | val | `BackupResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.atMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.freeAtEnd` | val | `Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.seen` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.target` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.shownIfWrittenAt` | fun | `fun BackupFinish.shownIfWrittenAt(atMs: Long): BackupFinish?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinishCodec` | object | `object BackupFinishCodec` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinishCodec.encode` | fun | `fun encode(f: BackupFinish): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinishCodec.decode` | fun | `fun decode(json: String, target: String = ""): BackupFinish?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings` | object | `object BackupEndings` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.toShow` | fun | `fun toShow(result: BackupResult, cancelledByUser: Boolean): BackupResult?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.CLOUD_RETRY_MINUTES` | val | `List<Long>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.CLOUD_RETRIES` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.unreachableAfter` | fun | `fun unreachableAfter(before: Int, result: BackupResult): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.RunAfter` | enum class | `class RunAfter` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.afterRun` | fun | `fun afterRun(result: BackupResult, retryIn: Long?, changed: Boolean, stopped: Boolean, queue: (Long) -> Boolean): RunAfter` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.unreachableToKeep` | fun | `fun unreachableToKeep(result: BackupResult, count: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.cloudRetryMinutes` | fun | `fun cloudRetryMinutes(result: BackupResult, unreachable: Int): Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes` | interface | `interface BackupRunNotes` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.planned` | fun | `fun planned(files: Int, bytes: Long, uploads: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.heartbeat` | fun | `fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.paused` | fun | `fun paused(kind: PauseKind?, held: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.uploadsLimit` | fun | `fun uploadsLimit(allowed: Int, usual: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.fileEnded` | fun | `fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_COPIED` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_ALREADY` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_FAILED` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_TOO_BIG` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_STOPPED` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_ERROR` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.None` | object | `object None : BackupRunNotes` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning` | class | `class BackupRunning` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning()` | constructor | `BackupRunning()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.enter` | fun | `fun enter()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.tryEnter` | fun | `fun tryEnter(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.exit` | fun | `fun exit()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.awaitIdle` | fun | `fun awaitIdle(timeoutMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.global` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry` | data class | `class TargetEntry(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry()` | constructor | `TargetEntry(val name: String, val sizeBytes: Long, val modifiedMs: Long, val isDir: Boolean, val ref: String? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.name` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.isDir` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.ref` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetUnavailable` | open class | `class TargetUnavailable(...) : IOException(message, cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetUnavailable()` | constructor | `TargetUnavailable(message: String, cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `CommitInterrupted` | class | `class CommitInterrupted : IOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `CommitInterrupted()` | constructor | `CommitInterrupted()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFull` | open class | `class TargetFull(...) : IOException(message, cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFull()` | constructor | `TargetFull(message: String, cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetReadOnly` | class | `class TargetReadOnly(...) : IOException(message, cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetReadOnly()` | constructor | `TargetReadOnly(message: String, cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFileTooBig` | class | `class TargetFileTooBig(...) : IOException(message, cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFileTooBig()` | constructor | `TargetFileTooBig(message: String, cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFull` | class | `class LedgerFull(...) : RuntimeException("...", cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFull()` | constructor | `LedgerFull(cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget` | interface | `interface BackupTarget` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.keepsModifiedTime` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.preflight` | fun | `fun preflight()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.freeBytes` | fun | `fun freeBytes(): Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.list` | fun | `fun list(dir: List<String>): List<TargetEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.open` | fun | `fun open(dir: List<String>, entry: TargetEntry): InputStream?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.startFile` | fun | `fun startFile(dir: List<String>, tempName: String): TargetFile` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.delete` | fun | `fun delete(dir: List<String>, name: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `StoredCopy` | data class | `class StoredCopy(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `StoredCopy()` | constructor | `StoredCopy(val sha256: String, val tag: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `StoredCopy.sha256` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `StoredCopy.tag` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile` | interface | `interface TargetFile` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.output` | val | `OutputStream` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.finish` | fun | `fun finish(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.readBack` | fun | `fun readBack(): InputStream?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.checkedByTarget` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.interruptWhen` | fun | `fun interruptWhen(stop: () -> Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.commit` | fun | `fun commit(name: String, modifiedMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.discard` | fun | `fun discard()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget` | interface | `interface KeyedTarget : BackupTarget` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.startFile` | fun | `fun startFile(source: BackupSource): TargetFile` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.alreadyHas` | fun | `fun alreadyHas(source: BackupSource): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.pathFor` | fun | `fun pathFor(source: BackupSource): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.storedAs` | fun | `fun storedAs(source: BackupSource): StoredCopy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.prepare` | fun | `fun prepare(ledgerRows: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.needsReplan` | fun | `fun needsReplan(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.isThere` | fun | `fun isThere(record: BackupRecord): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.planned` | fun | `fun planned(pending: Int, ledgerRows: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.lostCount` | fun | `fun lostCount(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.damagedCount` | fun | `fun damagedCount(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.finishRun` | fun | `fun finishRun()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.backUpAgain` | fun | `fun backUpAgain(places: Set<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.deletedMeanwhile` | fun | `fun deletedMeanwhile(): Map<String, Long>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.listed` | fun | `fun listed(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.noteEnd` | fun | `fun noteEnd(result: BackupResult): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.release` | fun | `fun release()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.uploadsAtOnce` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.uploadMemory` | fun | `fun uploadMemory(source: BackupSource): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.uploadMemoryBudget` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.readContents` | fun | `fun readContents(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.holderOf` | fun | `fun holderOf(source: BackupSource, sha256: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.deletions` | fun | `fun deletions(asked: Set<String>): Deletions?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.halt` | fun | `fun halt(on: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `Deletions` | class | `class Deletions(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `Deletions()` | constructor | `Deletions(val removedAt: Map<String, Long>, val liveAt: Map<String, Long> = emptyMap(), val fetchedBytes: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `Deletions.removedAt` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `Deletions.liveAt` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `Deletions.fetchedBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `SourceReader` | fun interface | `interface SourceReader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `SourceReader.open` | fun | `fun open(source: BackupSource): InputStream?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `SourceReader.stat` | fun | `fun stat(source: BackupSource): FileStat?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat` | data class | `class FileStat(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat()` | constructor | `FileStat(val sizeBytes: Long, val modifiedMs: Long, val generation: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat.generation` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger` | interface | `interface BackupLedger` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.records` | fun | `fun records(target: String): Map<String, BackupRecord>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.record` | fun | `fun record(target: String, record: BackupRecord)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.lastRun` | fun | `fun lastRun(target: String): BackupRun?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.setLastRun` | fun | `fun setLastRun(target: String, run: BackupRun)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.skipped` | fun | `fun skipped(target: String): Map<String, BackupSkip>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.skip` | fun | `fun skip(target: String, skip: BackupSkip)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.lastFinish` | fun | `fun lastFinish(target: String): BackupFinish?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.setFinish` | fun | `fun setFinish(target: String, finish: BackupFinish)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.markFinishShown` | fun | `fun markFinishShown(target: String, atMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.hasRoom` | fun | `fun hasRoom(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.clear` | fun | `fun clear(target: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.forget` | fun | `fun forget(target: String, key: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.removed` | fun | `fun removed(target: String): Map<String, BackupRemoved>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.markRemoved` | fun | `fun markRemoved(target: String, dest: String, atMs: Long): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.recordRemoved` | fun | `fun recordRemoved(target: String, removed: BackupRemoved)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.unremove` | fun | `fun unremove(target: String, dest: String): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTargetIds` | object | `object BackupTargetIds` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTargetIds.saf` | fun | `fun saf(tree: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTargetIds.cloud` | fun | `fun cloud(host: String, bucket: String, prefix: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts` | class | `class LedgerFacts(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts()` | constructor | `LedgerFacts(val records: Map<String, BackupRecord>, val skipped: Map<String, BackupSkip>, val removed: Map<String, BackupRemoved>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts.records` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts.skipped` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts.removed` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts.plan` | fun | `fun plan(sources: List<BackupSource>, isOnDrive: (BackupRecord) -> Boolean = { true }): com.markfoundry.sealedbucket.domain.BackupPlan` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFacts.of` | fun | `fun of(ledger: BackupLedger, target: String): LedgerFacts` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/DrivePresence.kt` | `DrivePresence` | class | `class DrivePresence(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/DrivePresence.kt` | `DrivePresence()` | constructor | `DrivePresence(private val target: BackupTarget)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/DrivePresence.kt` | `DrivePresence.isThere` | fun | `fun isThere(r: BackupRecord): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/PauseKind.kt` | `PauseKind` | enum class | `class PauseKind` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots` | class | `class UploadSlots internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.add` | fun | `fun add(index: Int, size: Long, memory: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.putBack` | fun | `fun putBack(index: Int, size: Long, memory: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.take` | fun | `fun take(limit: Int = slots, bigLimit: Int = Int.MAX_VALUE): Int?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.ended` | fun | `fun ended(index: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.MAX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.SMALL_BELOW` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `ThumbnailMaker` | fun interface | `interface ThumbnailMaker` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `ThumbnailMaker.make` | fun | `fun make(source: BackupSource): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup` | class | `class BucketSetup internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup()` | constructor | `BucketSetup(host: Host)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup.formatUsable` | fun | `fun formatUsable(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup.attempt` | fun | `fun attempt(to: Destination, credentials: BucketCredentials, stop: () -> Boolean): SetupAttempt?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt` | class | `class SetupAttempt internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.destination` | val | `Destination` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.cancel` | fun | `fun cancel()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.probe` | fun | `fun probe(): CloudSetup.Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.newKeys` | fun | `fun newKeys(): SetupKeys` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.create` | fun | `fun create(keys: SetupKeys, live: () -> Boolean = { true }): CloudSetup.Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.open` | fun | `fun open(code: CloudCode): Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.writeMarker` | fun | `fun writeMarker(keys: SetupKeys, live: () -> Boolean = { true }): CloudSetup.Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.heldBefore` | fun | `fun heldBefore(keys: SetupKeys): Held` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.keep` | fun | `fun keep(keys: SetupKeys)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened` | sealed interface | `interface Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Ok` | class | `class Ok(...) : Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Ok()` | constructor | `Ok(val keys: SetupKeys)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Ok.keys` | val | `SetupKeys` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.WrongCode` | data object | `object WrongCode : Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed` | class | `class Failed(...) : Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed.cause` | val | `IOException` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Held` | enum class | `class Held` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys` | class | `class SetupKeys internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.code` | val | `CloudCode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.usable` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.copy` | fun | `fun copy(): SetupKeys?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.discard` | fun | `fun discard()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode` | class | `class CloudCode private constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.groups` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.text` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.lastFour` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.matchesLastFour` | fun | `fun matchesLastFour(input: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.forSpeech` | fun | `fun forSpeech(): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.copy` | fun | `fun copy(): CloudCode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.wipe` | fun | `fun wipe()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed` | sealed interface | `interface Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.Ok` | data class | `class Ok(...) : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.Ok()` | constructor | `Ok(val code: CloudCode)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.Ok.code` | val | `CloudCode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.WrongLength` | data class | `class WrongLength(...) : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.WrongLength()` | constructor | `WrongLength(val characters: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.WrongLength.characters` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadCharacter` | data class | `class BadCharacter(...) : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadCharacter()` | constructor | `BadCharacter(val char: Char)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadCharacter.char` | val | `Char` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadChecksum` | data object | `object BadChecksum : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.VaultCode` | data object | `object VaultCode : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.SECRET_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.normalize` | fun | `fun normalize(input: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.parse` | fun | `fun parse(input: String): Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.formatPartial` | fun | `fun formatPartial(input: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.normalizeTyped` | fun | `fun normalizeTyped(input: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry` | data class | `class CloudEntry(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry()` | constructor | `CloudEntry(val id: String, val name: String, val folder: String, val mime: String, val size: Long, val modifiedMs: Long, val takenMs: Long, val width: Int, v...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.name` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.folder` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.mime` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.takenMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.width` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.height` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.privateFolder` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.sha256` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.thumbnail` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.atMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.rebuilt` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.toJson` | fun | `fun toJson(withHash: Boolean = true): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.blockJson` | fun | `fun blockJson(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.MAX_BLOCK_JSON` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line` | sealed interface | `interface Line` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Entry` | class | `class Entry(...) : Line` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Entry()` | constructor | `Entry(val entry: CloudEntry)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Entry.entry` | val | `CloudEntry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Newer` | data object | `object Newer : Line` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Malformed` | data object | `object Malformed : Line` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.parseLine` | fun | `fun parseLine(line: String): Line` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.fromJson` | fun | `fun fromJson(line: String): CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.lines` | fun | `fun lines(entries: List<CloudEntry>): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.parseLines` | fun | `fun parseLines(plain: ByteArray): List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.segment` | fun | `fun segment(seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList()): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment` | class | `class Segment(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment()` | constructor | `Segment(val seq: Int, val replaces: List<Int>, val entries: List<CloudEntry>, val malformed: Int = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.seq` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.replaces` | val | `List<Int>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.entries` | val | `List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.malformed` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.parseSegment` | fun | `fun parseSegment(plain: ByteArray): Segment?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.merge` | fun | `fun merge(all: List<CloudEntry>): List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudWhy` | enum class | `class CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat` | object | `object CloudFormat` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.VERSION` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.MARKER_MAX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_ORIGINAL` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_THUMB` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_INDEX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_KEY` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_SHARE` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_USER_DATA` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.HEADER` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.SALT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.TAG` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.META_PLAIN` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.META_BLOCK` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.ID_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.NO_ID` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.TOP_NAMES` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.prefixClashes` | fun | `fun prefixClashes(prefix: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkLog2` | fun | `fun chunkLog2(kind: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkSize` | fun | `fun chunkSize(kind: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.dataStart` | fun | `fun dataStart(kind: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkCount` | fun | `fun chunkCount(plain: Long, chunk: Int): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.objectLength` | fun | `fun objectLength(kind: Int, plain: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.plainLength` | fun | `fun plainLength(kind: Int, length: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkStart` | fun | `fun chunkStart(kind: Int, index: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.header` | fun | `fun header(kind: Int, salt: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.parseHeader` | fun | `fun parseHeader(header: ByteArray, expectedKind: Int): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets` | class | `class CloudSecrets(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets()` | constructor | `CloudSecrets(private val file: File, private val deviceKey: SecretWrap)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved` | class | `class Saved(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved()` | constructor | `Saved(val keyId: String, val secret: String, val code: CloudCode, val master: ByteArray, val targetId: String = "")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.keyId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.secret` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.code` | val | `CloudCode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.master` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.targetId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.exists` | fun | `fun exists(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.save` | fun | `fun save(keyId: String, secret: String, code: CloudCode, master: ByteArray, targetId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.load` | fun | `fun load(): Saved?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup` | object | `object CloudSetup` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe` | sealed interface | `interface Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.New` | data object | `object New : Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Existing` | data class | `class Existing(...) : Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Existing()` | constructor | `Existing(val check: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Existing.check` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Partial` | data object | `object Partial : Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.NotEmpty` | data object | `object NotEmpty : Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed` | data class | `class Failed(...) : Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed.cause` | val | `IOException` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created` | sealed interface | `interface Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Done` | data object | `object Done : Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed` | data class | `class Failed(...) : Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed.cause` | val | `IOException` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Occupied` | data object | `object Occupied : Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Cancelled` | data object | `object Cancelled : Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.EmptyKey` | data object | `object EmptyKey : Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened` | sealed interface | `interface Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Ok` | class | `class Ok(...) : Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Ok()` | constructor | `Ok(val master: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Ok.master` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.WrongCode` | data object | `object WrongCode : Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed` | data class | `class Failed(...) : Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed.cause` | val | `IOException` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState` | class | `class CloudState(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState()` | constructor | `CloudState(private val file: File?, private val stamp: String? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.reopen` | fun | `fun reopen()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.add` | fun | `fun add(name: String, uploadId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.remove` | fun | `fun remove(name: String, uploadId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.all` | fun | `fun all(): List<Pair<String, String>>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.abortFailed` | fun | `fun abortFailed(name: String, uploadId: String): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.reconciledAtMs` | fun | `fun reconciledAtMs(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setReconciled` | fun | `fun setReconciled(atMs: Long, nextSeq: Int, newLost: Collection<String>, newDamaged: Int, done: Boolean = true, adoptedUpTo: String = "")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.adoptedUpTo` | fun | `fun adoptedUpTo(): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.restartSequence` | fun | `fun restartSequence()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.clearReconciled` | fun | `fun clearReconciled()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.format` | fun | `fun format(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.sawFormat` | fun | `fun sawFormat(version: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.lostIds` | fun | `fun lostIds(): Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.damagedSegments` | fun | `fun damagedSegments(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setLoss` | fun | `fun setLoss(ids: Collection<String>, damagedSegments: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.nextSeq` | fun | `fun nextSeq(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.seqKnown` | fun | `fun seqKnown(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setNextSeq` | fun | `fun setNextSeq(n: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.unreachableRuns` | fun | `fun unreachableRuns(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setUnreachableRuns` | fun | `fun setUnreachableRuns(runs: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.lossChanges` | val | `StateFlow<Long>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog` | interface | `interface CoreLog` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.d` | fun | `fun d(tag: String, message: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.i` | fun | `fun i(tag: String, message: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.w` | fun | `fun w(tag: String, message: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.None` | object | `object None : CoreLog` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint` | data class | `class Fingerprint(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint()` | constructor | `Fingerprint(val size: Long, val sha256: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.sha256` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.of` | fun | `fun of(file: File): Fingerprint` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.of` | fun | `fun of(input: InputStream, each: ((ByteArray, Int) -> Unit)? = null): Fingerprint` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination` | data class | `class Destination(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination()` | constructor | `Destination(val host: String, val bucket: String, val prefix: String, val region: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.bucket` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.prefix` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.region` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.targetId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `BucketDoors` | fun interface | `interface BucketDoors` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `BucketDoors.open` | fun | `fun open(to: Destination, credentials: () -> BucketCredentials): BucketDoor?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host` | class | `class Host(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host()` | constructor | `Host(val keep: File, val cache: File, val wrap: SecretWrap, val doors: BucketDoors, val consent: BucketConsent, val log: CoreLog = CoreLog.None, val elapsedM...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.keep` | val | `File` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.cache` | val | `File` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.wrap` | val | `SecretWrap` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.doors` | val | `BucketDoors` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.consent` | val | `BucketConsent` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.log` | val | `CoreLog` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.elapsedMs` | val | `() -> Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost` | class | `class LibraryHost(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost()` | constructor | `LibraryHost(val link: () -> Link, val phone: () -> PhoneSide, val ledger: BackupLedger, val uriOf: (BackupSource) -> String, val privateFolder: (String) -> B...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.link` | val | `() -> Link` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.phone` | val | `() -> PhoneSide` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.ledger` | val | `BackupLedger` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.uriOf` | val | `(BackupSource) -> String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.privateFolder` | val | `(String) -> Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.savedCap` | val | `() -> Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts` | class | `class BackupParts(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts()` | constructor | `BackupParts(val thumbnails: ThumbnailMaker, val isPrivate: (BackupSource) -> Boolean, val link: () -> Link)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts.thumbnails` | val | `ThumbnailMaker` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts.isPrivate` | val | `(BackupSource) -> Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts.link` | val | `() -> Link` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions` | class | `class BackupOptions(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions()` | constructor | `BackupOptions(val uploads: Int = BucketBackupTarget.DEFAULT_UPLOADS, val skipDuplicates: Boolean = true)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions.uploads` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions.skipDuplicates` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository` | class | `class Repository internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository()` | constructor | `Repository(host: Host, destination: () -> Destination?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target` | sealed interface | `interface Target` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Ready` | class | `class Ready(...) : Target` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Ready()` | constructor | `Ready(val target: KeyedTarget)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Ready.target` | val | `KeyedTarget` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Cannot` | class | `class Cannot(...) : Target` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Cannot.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.formatUsable` | fun | `fun formatUsable(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.canForgetKeys` | fun | `fun canForgetKeys(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.cannotStart` | fun | `fun cannotStart(): CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.links` | fun | `fun links(doors: ShareDoors): ShareLinks` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.stamp` | fun | `fun stamp(): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Waiting` | class | `class Waiting(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Waiting()` | constructor | `Waiting(val leaving: Set<String>, val comingBack: Set<String>, val begun: Set<String> = emptySet())` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Waiting.leaving` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Waiting.comingBack` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Waiting.begun` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.waiting` | fun | `fun waiting(): Waiting?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.restore` | fun | `fun restore(parts: LibraryHost): RestoreJob` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.backupTarget` | fun | `fun backupTarget(parts: BackupParts, options: BackupOptions = BackupOptions(), stop: () -> Boolean): Target` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.library` | fun | `fun library(parts: LibraryHost): LibraryVisit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.savedCopies` | fun | `fun savedCopies(cap: () -> Long): SavedCopies` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.sweepSaved` | fun | `fun sweepSaved(cap: () -> Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.sweepOpen` | fun | `fun sweepOpen(cap: () -> Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.forgetGone` | fun | `fun forgetGone(ids: Set<String>, cap: () -> Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.clearSavedCopies` | fun | `fun clearSavedCopies()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.clearSaved` | fun | `fun clearSaved()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.forgetKeys` | fun | `fun forgetKeys(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.forgetLocal` | fun | `fun forgetLocal(phone: PhoneSide)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/SealedBucketInternal.kt` | `SealedBucketInternal` | annotation class | `class SealedBucketInternal` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/SecretWrap.kt` | `SecretWrap` | interface | `interface SecretWrap` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/SecretWrap.kt` | `SecretWrap.seal` | fun | `fun seal(plain: ByteArray, ad: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/SecretWrap.kt` | `SecretWrap.open` | fun | `fun open(sealed: ByteArray, ad: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareDoors` | fun interface | `interface ShareDoors` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareDoors.open` | fun | `fun open(host: String, consent: ShareConsent, token: () -> String?): ShareDoor?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks` | class | `class ShareLinks internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.site` | fun | `fun site(): ShareSite?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.saveSite` | fun | `fun saveSite(site: ShareSite)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.list` | fun | `fun <T> list(block: (ShareList) -> T): T?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.liveCount` | fun | `fun liveCount(nowMs: Long): Int?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.service` | fun | `fun service(): ServiceRegistrar?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.forget` | fun | `fun forget()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy` | object | `object CachePolicy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.HOUR_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.DAY_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.KEEP_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.RECENT_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.KEEP_RECENT_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.MB` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.GB` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.RESERVE_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.CAP_CHOICES` | val | `List<Long>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.DEFAULT_CAP` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept` | data class | `class Kept(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept()` | constructor | `Kept(val id: String, val takenMs: Long, val lastAccessMs: Long, val bytes: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.takenMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.lastAccessMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.bytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.capOrDefault` | fun | `fun capOrDefault(bytes: Long?): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.isRecent` | fun | `fun isRecent(takenMs: Long, nowMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.expiresAtMs` | fun | `fun expiresAtMs(k: Kept, nowMs: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.isExpired` | fun | `fun isExpired(k: Kept, nowMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.capFor` | fun | `fun capFor(cap: Long, savedBytes: Long, freeBytes: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.evictionOrder` | fun | `fun evictionOrder(nowMs: Long): Comparator<Kept>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.toEvict` | fun | `fun toEvict(kept: Collection<Kept>, open: Set<String>, cap: Long, nowMs: Long): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit` | data class | `class Admit(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit()` | constructor | `Admit(val admitted: Boolean, val evict: List<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit.admitted` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit.evict` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.admit` | fun | `fun admit(incoming: Long, kept: Collection<Kept>, open: Set<String>, cap: Long, nowMs: Long): Admit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.thumbOrder` | fun | `fun thumbOrder(nowMs: Long): Comparator<Kept>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.thumbsToEvict` | fun | `fun thumbsToEvict(kept: Collection<Kept>, goal: Long, nowMs: Long): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject` | class | `class ChunkedObject internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.idHex` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.block` | val | `CloudEntry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.keptHead` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.objectLength` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.chunkCount` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.plainOf` | fun | `fun plainOf(index: Long): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks` | object | `object CloudChunks` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.CHUNK` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.HEAD` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.PHOTO_WINDOW` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.VIDEO_WINDOW` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.head` | fun | `fun head(reader: CloudReader, idHex: String, listedSize: Long, fetch: RangeFetch, store: SealedStore? = null): ChunkedObject` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.headAgain` | fun | `fun headAgain(reader: CloudReader, obj: ChunkedObject, fetch: RangeFetch, store: SealedStore?): ChunkedObject` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.window` | fun | `fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, sink: (index: Long, plain: ByteArray, length: Int) -> Unit)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.window` | fun | `fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, store: SealedStore?, sink: (index: Long, plain: ByteArray, le...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.fromStore` | fun | `fun fromStore(reader: CloudReader, obj: ChunkedObject, index: Long, store: SealedStore, sink: (index: Long, plain: ByteArray, length: Int) -> Unit): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary` | interface | `interface CloudLibrary` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.state` | val | `StateFlow<LibraryState>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.read` | fun | `fun read(scope: CoroutineScope, allowMetered: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.details` | fun | `fun details(id: String): CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.olderCopies` | fun | `fun olderCopies(id: String): List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.phonePlace` | fun | `fun phonePlace(id: String): PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.thumbs` | val | `ThumbSource` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.originals` | val | `OriginalOpener` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.clearSaved` | fun | `fun clearSaved()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState` | sealed interface | `interface LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.rows` | val | `LibraryRows?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Idle` | data object | `object Idle : LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading` | data class | `class Reading(...) : LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading()` | constructor | `Reading(val done: Int, val total: Int, override val rows: LibraryRows?, val savedAtMs: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading.done` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading.total` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready` | data class | `class Ready(...) : LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready()` | constructor | `Ready(override val rows: LibraryRows, val health: LibraryHealth, val savedAtMs: Long, val fresh: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready.health` | val | `LibraryHealth` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready.fresh` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Offline` | data class | `class Offline(...) : LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Offline()` | constructor | `Offline(override val rows: LibraryRows?, val savedAtMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Offline.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk` | data class | `class NeedsMeteredOk(...) : LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk()` | constructor | `NeedsMeteredOk(val estimateBytes: Long, override val rows: LibraryRows?, val savedAtMs: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk.estimateBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused` | data class | `class Refused(...) : LibraryState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused()` | constructor | `Refused(val why: CloudWhy, override val rows: LibraryRows? = null, val savedAtMs: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace` | sealed interface | `interface PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.Here` | data class | `class Here(...) : PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.Here()` | constructor | `Here(val folder: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.Here.folder` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.InTrash` | data object | `object InTrash : PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.NotFound` | data object | `object NotFound : PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.NotChecked` | data object | `object NotChecked : PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ObjectsCheck` | enum class | `class ObjectsCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth` | data class | `class LibraryHealth(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth()` | constructor | `LibraryHealth(val unreadable: Int = 0, val gaps: Int = 0, val badLines: Int = 0, val lost: Int = 0, val keyObjectMissing: Boolean = false, val objects: Objec...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.unreadable` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.gaps` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.badLines` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.lost` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.keyObjectMissing` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.objects` | val | `ObjectsCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.unlisted` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.hidden` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.moreToRead` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.damagedDeletes` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.damaged` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.complete` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows` | interface | `interface LibraryRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.size` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.entryCount` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.entryBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.id` | fun | `fun id(i: Int): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.takenMs` | fun | `fun takenMs(i: Int): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.sizeBytes` | fun | `fun sizeBytes(i: Int): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.mime` | fun | `fun mime(i: Int): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.isVideo` | fun | `fun isVideo(i: Int): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.width` | fun | `fun width(i: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.height` | fun | `fun height(i: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.isPrivate` | fun | `fun isPrivate(i: Int): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.hasThumb` | fun | `fun hasThumb(i: Int): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.onPhone` | fun | `fun onPhone(i: Int): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.lost` | fun | `fun lost(i: Int): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.olderCount` | fun | `fun olderCount(i: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.indexOf` | fun | `fun indexOf(id: String): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.EMPTY` | val | `LibraryRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow` | data class | `class LibraryRow(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow()` | constructor | `LibraryRow(val id: String, val takenMs: Long, val sizeBytes: Long, val mime: String, val width: Int = 0, val height: Int = 0, val isPrivate: Boolean = false,...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.takenMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.mime` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.width` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.height` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.isPrivate` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.hasThumb` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.onPhone` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.lost` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.olderCount` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.isVideo` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ListRows` | class | `class ListRows(...) : LibraryRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ListRows()` | constructor | `ListRows(private val rows: List<LibraryRow>, entryCount: Int? = null, entryBytes: Long? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenWhy` | enum class | `class OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbSource` | interface | `interface ThumbSource` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbSource.jpeg` | fun | `fun jpeg(id: String, allowMetered: Boolean): ThumbResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbSource.onPhone` | fun | `fun onPhone(id: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult` | sealed interface | `interface ThumbResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Jpeg` | class | `class Jpeg(...) : ThumbResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Jpeg()` | constructor | `Jpeg(val bytes: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Jpeg.bytes` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.None` | data object | `object None : ThumbResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Damaged` | data object | `object Damaged : ThumbResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable` | data class | `class Unavailable(...) : ThumbResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable()` | constructor | `Unavailable(val why: OpenWhy, val refused: CloudWhy? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable.why` | val | `OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener` | interface | `interface OriginalOpener` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener.photo` | fun | `fun photo(id: String, allowMetered: Boolean, progress: (done: Long, total: Long) -> Unit): OpenResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener.video` | fun | `fun video(id: String, allowMetered: Boolean): VideoHandle` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener.onPhone` | fun | `fun onPhone(id: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult` | sealed interface | `interface OpenResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InMemory` | class | `class InMemory(...) : OpenResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InMemory()` | constructor | `InMemory(val bytes: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InMemory.bytes` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InCache` | class | `class InCache(...) : OpenResult, AutoCloseable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InCache()` | constructor | `InCache(val file: File, private val release: () -> Unit)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InCache.file` | val | `File` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed` | data class | `class Failed(...) : OpenResult` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed()` | constructor | `Failed(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed.why` | val | `OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed.needBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `VideoHandle` | interface | `interface VideoHandle : AutoCloseable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `VideoHandle.uri` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `VideoHandle.source` | val | `ChunkSource` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSource` | interface | `interface ChunkSource` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSource.open` | fun | `fun open(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSource.read` | fun | `fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException` | class | `class ChunkSourceException(...) : IOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException()` | constructor | `ChunkSourceException(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException.why` | val | `OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException.needBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue` | interface | `interface RestoreQueue` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.state` | val | `StateFlow<RestoreState>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.check` | fun | `fun check(ids: List<String>): RestoreCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.start` | fun | `fun start(ids: List<String>, allowMetered: Boolean): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.stop` | fun | `fun stop()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.continueNow` | fun | `fun continueNow()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.retryFailed` | fun | `fun retryFailed()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.clearNow` | fun | `fun clearNow(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.networkNow` | fun | `fun networkNow(allowMetered: Boolean): RestoreNetwork?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreNetwork` | enum class | `class RestoreNetwork` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreStatus` | enum class | `class RestoreStatus` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreWhy` | enum class | `class RestoreWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState` | data class | `class RestoreState(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState()` | constructor | `RestoreState(val status: RestoreStatus = RestoreStatus.IDLE, val total: Int = 0, val restored: Int = 0, val alreadyHere: Int = 0, val inTrash: Int = 0, val f...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.status` | val | `RestoreStatus` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.total` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.restored` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.alreadyHere` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.inTrash` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.failed` | val | `Map<RestoreWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.failedIds` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.bytesTotal` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.bytesDone` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.needBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.allowMetered` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.datesNotKept` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.failedCount` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.left` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreRefusal` | enum class | `class RestoreRefusal` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck` | data class | `class RestoreCheck(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck()` | constructor | `RestoreCheck(val photos: Int, val videos: Int, val bytes: Long, val freeBytes: Long, val alreadyHere: Int = 0, val refusals: List<RestoreRefusal> = emptyList())` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.photos` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.videos` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.bytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.freeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.alreadyHere` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.refusals` | val | `List<RestoreRefusal>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.count` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.allowed` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `Link` | enum class | `class Link` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader` | class | `class CloudReader @SealedBucketInternal constructor(...) : AutoCloseable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.stamp` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.targetId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.lostIds` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.closed` | var | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.reads` | val | `BucketReads` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.newReads` | fun | `fun newReads(stop: () -> Boolean = { false }): BucketReads` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.link` | fun | `fun link(): Link` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.gate` | fun | `fun gate(allowMetered: Boolean): OpenWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck` | sealed interface | `interface RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Ok` | data class | `class Ok(...) : RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Ok()` | constructor | `Ok(val keyObjectMissing: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Ok.keyObjectMissing` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Refused` | data class | `class Refused(...) : RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Refused()` | constructor | `Refused(val why: CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Refused.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Unreachable` | data object | `object Unreachable : RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Closed` | data object | `object Closed : RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.check` | fun | `fun check(): RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.closeWith` | fun | `fun closeWith(job: Job)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.INTERACTIVE_TRIES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy` | sealed interface | `interface BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.Whole` | data class | `class Whole(...) : BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.Whole()` | constructor | `Whole(val size: Long, val sha256: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.Whole.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.Whole.sha256` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.Missing` | data object | `object Missing : BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.OtherSize` | data class | `class OtherSize(...) : BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.OtherSize()` | constructor | `OtherSize(val size: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.OtherSize.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.NotSame` | data object | `object NotSame : BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.NoHash` | data object | `object NoHash : BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketCopy.NotChecked` | data object | `object NotChecked : BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `BucketLook` | enum class | `class BucketLook` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack` | data class | `class CopyReadBack(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack()` | constructor | `CopyReadBack(val wholeUpTo: Long = WHOLE_UP_TO, val inFull: Boolean = false)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack.wholeUpTo` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack.inFull` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack.spotChecks` | fun | `fun spotChecks(size: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack.bytesFor` | fun | `fun bytesFor(size: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyReadBack.WHOLE_UP_TO` | const val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadBackSeen` | class | `class ReadBackSeen internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadBackSeen.whole` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadBackSeen.tag` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadBackSeen.parts` | val | `List<ReadPart>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadPart` | class | `class ReadPart internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadPart.offset` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadPart.length` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `ReadPart.sha256` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheckWhy` | enum class | `class CopyCheckWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck` | class | `class CopyCheck internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open` | sealed interface | `interface Open` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Ready` | class | `class Ready(...) : Open` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Ready()` | constructor | `Ready(val check: CopyCheck)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Ready.check` | val | `CopyCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Cannot` | class | `class Cannot(...) : Open` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Cannot()` | constructor | `Cannot(val why: CopyCheckWhy, val refused: CloudWhy? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Cannot.why` | val | `CopyCheckWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.Open.Cannot.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.targetId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.stamp` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.verify` | fun | `fun verify(objectPath: String, size: Long, stop: () -> Boolean = { false }): BucketCopy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.tagOf` | fun | `fun tagOf(objectPath: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.readBackOf` | fun | `fun readBackOf(objectPath: String): ReadBackSeen?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.look` | fun | `fun look(expected: Map<String, BucketCopy.Whole>, tags: Map<String, String> = emptyMap(), strict: Boolean = false): Map<String, BucketLook>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.lookAfter` | fun | `fun lookAfter(expected: Map<String, BucketCopy.Whole>, tags: Map<String, String> = emptyMap()): Map<String, BucketLook>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.close` | fun | `fun close()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.isChecksumTag` | fun | `fun isChecksumTag(tag: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.of` | fun | `fun of(repository: Repository, scope: CoroutineScope, link: () -> Link, wanted: Collection<String>? = null, log: CoreLog = CoreLog.None, readBack: CopyReadBa...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CopyCheck.kt` | `CopyCheck.refusalOf` | fun | `fun refusalOf(repository: Repository, scope: CoroutineScope, link: () -> Link, log: CoreLog = CoreLog.None): Open.Cannot?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MarksPending` | class | `class MarksPending(...) : LibraryRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MarksPending()` | constructor | `MarksPending(private val rows: LibraryRows)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit` | class | `class LibraryVisit @SealedBucketInternal constructor(...) : CloudLibrary, ShareMaker` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.meteredAllowed` | var | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.screenStarted` | fun | `fun screenStarted()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.screenStopped` | fun | `fun screenStopped()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.end` | fun | `fun end()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.RECHECK_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `ShareMaker` | interface | `interface ShareMaker` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `ShareMaker.entries` | fun | `fun entries(ids: List<String>): List<CloudEntry>?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `ShareMaker.make` | fun | `fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean): MadeLink` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink` | class | `class MadeLink(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink()` | constructor | `MadeLink(val created: ShareCreated, val listed: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink.created` | val | `ShareCreated` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink.listed` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies` | data class | `class SavedCopies(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies()` | constructor | `SavedCopies(val items: Int, val bytes: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies.items` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies.bytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found` | sealed interface | `interface Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here` | data class | `class Here(...) : Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here()` | constructor | `Here(val folder: String, val how: How, val newRow: BackupSource? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here.folder` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here.how` | val | `How` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here.newRow` | val | `BackupSource?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.InTrash` | data object | `object InTrash : Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.NotHere` | data object | `object NotHere : Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.NeedsDownload` | data object | `object NeedsDownload : Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.CannotTell` | data object | `object CannotTell : Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow` | data class | `class PhoneRow(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow()` | constructor | `PhoneRow(val mediaId: Long, val relativePath: String, val name: String, val sizeBytes: Long, val modifiedMs: Long, val generation: Long, val takenMs: Long, v...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.mediaId` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.relativePath` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.name` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.generation` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.takenMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.trashed` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.video` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.untyped` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `View` | enum class | `class View` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `NoLocationAccess` | class | `class NoLocationAccess(...) : IOException("...", cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `NoLocationAccess()` | constructor | `NoLocationAccess(cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide` | interface | `interface PhoneSide` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.seesEverything` | fun | `fun seesEverything(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.readsOriginals` | fun | `fun readsOriginals(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.library` | fun | `fun library(): List<BackupSource>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.sameSize` | fun | `fun sameSize(sizeBytes: Long): List<PhoneRow>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.row` | fun | `fun row(row: PhoneRow): PhoneRow?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.hash` | fun | `fun hash(row: PhoneRow, view: View): Fingerprint` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.freeBytes` | fun | `fun freeBytes(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.create` | fun | `fun create(entry: CloudEntry): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.look` | fun | `fun look(uri: String): RowState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.open` | fun | `fun open(uri: String): PendingFile?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.keepDate` | fun | `fun keepDate(uri: String, timeMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.publish` | fun | `fun publish(uri: String): PublishedRow` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.delete` | fun | `fun delete(uri: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.sweepUntracked` | fun | `fun sweepUntracked(tracked: Set<String>, waiting: List<CloudEntry>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneFull` | class | `class PhoneFull(...) : IOException("...", cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneFull()` | constructor | `PhoneFull(cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow` | data class | `class PublishedRow(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow()` | constructor | `PublishedRow(val mediaId: Long, val relativePath: String, val name: String, val sizeBytes: Long, val modifiedMs: Long, val key: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.mediaId` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.relativePath` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.name` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState` | sealed interface | `interface RowState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Gone` | data object | `object Gone : RowState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Pending` | data class | `class Pending(...) : RowState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Pending()` | constructor | `Pending(val length: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Pending.length` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Published` | data class | `class Published(...) : RowState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Published()` | constructor | `Published(val row: PublishedRow)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Published.row` | val | `PublishedRow` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile` | interface | `interface PendingFile : Closeable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.length` | fun | `fun length(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.cut` | fun | `fun cut(length: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.read` | fun | `fun read(): InputStream` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.write` | fun | `fun write(position: Long, bytes: ByteArray, offset: Int, length: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.sync` | fun | `fun sync()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader` | interface | `interface BucketReader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.check` | fun | `fun check(): CloudReader.RepoCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.gate` | fun | `fun gate(allowMetered: Boolean): OpenWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.head` | fun | `fun head(id: String, listedSize: Long): ChunkedObject` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.window` | fun | `fun window(obj: ChunkedObject, first: Long, count: Int, sink: (index: Long, plain: ByteArray, length: Int) -> Unit)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerSide` | interface | `interface LedgerSide` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerSide.records` | fun | `fun records(): Map<String, BackupRecord>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerSide.record` | fun | `fun record(record: BackupRecord)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerOf` | class | `class LedgerOf(...) : LedgerSide` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerOf()` | constructor | `LedgerOf(private val ledger: BackupLedger, private val targetId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreStop` | enum class | `class RestoreStop(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreStop.status` | val | `RestoreStatus` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine` | class | `class RestoreEngine(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine()` | constructor | `RestoreEngine(private val queue: RestoreQueueFile, private val bucket: BucketReader, private val phone: PhoneSide, private val ledger: LedgerSide, private va...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.run` | fun | `fun run(): RestoreState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.RESERVE_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.SYNC_EVERY` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.dateOf` | fun | `fun dateOf(entry: CloudEntry): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen` | data class | `class Chosen(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen()` | constructor | `Chosen(val id: String, val size: Long, val video: Boolean, val onPhone: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.video` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.onPhone` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts` | data class | `class RestoreFacts(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts()` | constructor | `RestoreFacts(val seesEverything: Boolean, val readsOriginals: Boolean, val freeBytes: Long, val backupActive: Boolean, val restoreQueued: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.seesEverything` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.readsOriginals` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.freeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.backupActive` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.restoreQueued` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.chosen` | fun | `fun chosen(ids: List<String>, rows: LibraryRows?, details: suspend (String) -> CloudEntry?): List<Chosen>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.check` | fun | `fun check(chosen: List<Chosen>, f: RestoreFacts): RestoreCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreSession` | class | `class RestoreSession internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreSession.stamp` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreSession.targetId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen` | sealed interface | `interface RestoreOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Ready` | class | `class Ready internal constructor(...) : RestoreOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Ready.session` | val | `RestoreSession` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Cannot` | class | `class Cannot(...) : RestoreOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Cannot()` | constructor | `Cannot(val why: CloudWhy?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Cannot.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob` | class | `class RestoreJob internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.state` | fun | `fun state(): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.stop` | fun | `fun stop(): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.continueNow` | fun | `fun continueNow(): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.retryFailed` | fun | `fun retryFailed(): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.pause` | fun | `fun pause(status: RestoreStatus, refused: CloudWhy? = null): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.endDeleted` | fun | `fun endDeleted(ids: Set<String>): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.clear` | fun | `fun clear(phone: PhoneSide)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.open` | fun | `fun open(scope: CoroutineScope): RestoreOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.queueOf` | fun | `fun queueOf(session: RestoreSession): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.beginIn` | fun | `fun beginIn(session: RestoreSession, items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide): RestoreState?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.check` | fun | `fun check(chosen: List<Chosen>, backupActive: () -> Boolean, restoreWorkActive: () -> Boolean): RestoreCheck` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.runIn` | fun | `fun runIn(session: RestoreSession, stop: () -> RestoreStop?, onState: (RestoreState) -> Unit = {}): RestoreState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run` | sealed interface | `interface Run` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Ended` | class | `class Ended(...) : Run` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Ended()` | constructor | `Ended(val state: RestoreState)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Ended.state` | val | `RestoreState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Cannot` | class | `class Cannot(...) : Run` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Cannot()` | constructor | `Cannot(val why: CloudWhy?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Cannot.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.NoQueue` | data object | `object NoQueue : Run` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.begin` | fun | `fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.run` | fun | `fun run(scope: CoroutineScope, stop: () -> RestoreStop?, onState: (RestoreState) -> Unit = {}): Run` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Step` | enum class | `class Step` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Step.ended` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem` | data class | `class QueuedItem(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem()` | constructor | `QueuedItem(val id: String, val size: Long, val step: Step = Step.WAITING, val uri: String? = null, val done: Long = 0, val why: RestoreWhy? = null, val dateL...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.step` | val | `Step` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.uri` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.done` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.why` | val | `RestoreWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.dateLost` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.shown` | val | `Shown?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown` | data class | `class Shown(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown()` | constructor | `Shown(val mediaId: Long, val sizeBytes: Long, val modifiedMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.mediaId` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.same` | fun | `fun same(row: PublishedRow): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.of` | fun | `fun of(row: PublishedRow)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData` | data class | `class QueueData(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData()` | constructor | `QueueData(val status: RestoreStatus, val items: List<QueuedItem>, val allowMetered: Boolean = false, val refused: CloudWhy? = null, val needBytes: Long = 0, ...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.status` | val | `RestoreStatus` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.items` | val | `List<QueuedItem>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.allowMetered` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.needBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.orphans` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.state` | fun | `fun state(): RestoreState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile` | class | `class RestoreQueueFile(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile()` | constructor | `RestoreQueueFile(private val file: File, private val stamp: String?, private val writer: (File, ByteArray) -> Unit = ::writeSynced, private val appender: (Fi...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.load` | fun | `fun load(): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.save` | fun | `fun save(data: QueueData): Unit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.begin` | fun | `fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.stop` | fun | `fun stop(): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.continueNow` | fun | `fun continueNow(): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.retryFailed` | fun | `fun retryFailed(): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.pause` | fun | `fun pause(status: RestoreStatus, refused: CloudWhy? = null): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.endDeleted` | fun | `fun endDeleted(ids: Set<String>): QueueData?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.delete` | fun | `fun delete(): Unit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.uris` | fun | `fun uris(): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.VERSION` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.FILE_NAME` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.writeSynced` | fun | `fun writeSynced(file: File, bytes: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.appendSynced` | fun | `fun appendSynced(file: File, bytes: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceWhy` | enum class | `class ServiceWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceFailed` | class | `class ServiceFailed(...) : IOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceFailed()` | constructor | `ServiceFailed(val why: ServiceWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceFailed.why` | val | `ServiceWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar` | class | `class ServiceRegistrar @SealedBucketInternal constructor(...) : ShareRegistrar` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.stop` | fun | `fun stop()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.ping` | fun | `fun ping()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.failure` | fun | `fun failure(code: Int): ServiceWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.reasonOf` | fun | `fun reasonOf(e: NetError): ServiceWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest` | class | `class ShareRequest(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest()` | constructor | `ShareRequest(val items: List<CloudEntry>, val expiry: ShareExpiry, val tier: ShareTier, val viewer: String, val title: String? = null, val allowMetered: Bool...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.items` | val | `List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.expiry` | val | `ShareExpiry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.tier` | val | `ShareTier` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.viewer` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.title` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.allowMetered` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed` | class | `class ShareFailed(...) : IOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed()` | constructor | `ShareFailed(val why: OpenWhy, val refused: CloudWhy? = null, val missing: List<String> = emptyList(), val damaged: List<String> = emptyList())` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.why` | val | `OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.missing` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.damaged` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRegistrationFailed` | class | `class ShareRegistrationFailed internal constructor(...) : IOException("...", cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRegistrationFailed.id` | val | `ShareId` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated` | class | `class ShareCreated(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated()` | constructor | `ShareCreated(val link: ShareLink, val record: ShareRecord, val endMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated.link` | val | `ShareLink` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated.record` | val | `ShareRecord` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated.endMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry` | sealed interface | `interface ShareExpiry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.durationMs` | val | `Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.allows` | fun | `fun allows(tier: ShareTier): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.endMs` | fun | `fun endMs(nowMs: Long): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.Fixed` | enum class | `class Fixed(...) : ShareExpiry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.Custom` | data class | `class Custom internal constructor(...) : ShareExpiry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.Custom.minutes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.DEFAULT` | val | `ShareExpiry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.choices` | fun | `fun choices(tier: ShareTier): List<Fixed>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.minMinutes` | fun | `fun minMinutes(tier: ShareTier): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.maxMinutes` | fun | `fun maxMinutes(tier: ShareTier): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.custom` | fun | `fun custom(minutes: Long, tier: ShareTier): Custom?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId` | class | `class ShareId private constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.hex` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.objectName` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.PREFIX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.random` | fun | `fun random(rng: (Int) -> ByteArray): ShareId` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.parse` | fun | `fun parse(hex: String): ShareId?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink` | class | `class ShareLink private constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.viewer` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.tier` | val | `ShareTier` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.id` | val | `ShareId` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.manifestUrl` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.text` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.s` | fun | `fun s(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.presigned` | fun | `fun presigned(viewer: String, s: ByteArray, id: ShareId, manifestUrl: String): ShareLink` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.service` | fun | `fun service(viewer: String, s: ByteArray, id: ShareId): ShareLink` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.parse` | fun | `fun parse(text: String): ShareLink?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList` | class | `class ShareList @SealedBucketInternal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.unreadable` | fun | `fun unreadable(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.all` | fun | `fun all(): List<ShareRecord>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.liveCount` | fun | `fun liveCount(nowMs: Long): Int?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.startOver` | fun | `fun startOver()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.markCancelled` | fun | `fun markCancelled(id: ShareId): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.remove` | fun | `fun remove(id: ShareId): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.FILE` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest` | class | `class ShareManifest(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest()` | constructor | `ShareManifest(val createdMs: Long, val endMs: Long, val title: String?, val items: List<Item>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.createdMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.endMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.title` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.items` | val | `List<Item>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item` | class | `class Item(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item()` | constructor | `Item(val id: String, val name: String, val mime: String, val size: Long, val width: Int, val height: Int, val takenMs: Long, val original: ByteArray, val thu...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.name` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.mime` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.width` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.height` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.takenMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.original` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.thumb` | val | `ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.urls` | val | `Urls?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls` | class | `class Urls(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls()` | constructor | `Urls(val original: String, val thumb: String?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls.original` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls.thumb` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.wipe` | fun | `fun wipe()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.toBytes` | fun | `fun toBytes(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read` | sealed interface | `interface Read` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Ok` | class | `class Ok(...) : Read` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Ok()` | constructor | `Ok(val manifest: ShareManifest)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Ok.manifest` | val | `ShareManifest` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Newer` | data object | `object Newer : Read` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Damaged` | data object | `object Damaged : Read` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.VERSION` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.MAX_ITEMS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.MAX_TITLE` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.TOP_KEYS` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.ITEM_KEYS` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.URL_KEYS` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.read` | fun | `fun read(plain: ByteArray, tier: ShareTier): Read` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareState` | enum class | `class ShareState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord` | class | `class ShareRecord(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord()` | constructor | `ShareRecord(val id: ShareId, s: ByteArray, val tier: ShareTier, val createdMs: Long, val endMs: Long, val photos: Int, val videos: Int, val link: String, val...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.id` | val | `ShareId` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.tier` | val | `ShareTier` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.createdMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.endMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.photos` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.videos` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.link` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.serviceHost` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.cancelled` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.s` | fun | `fun s(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.state` | fun | `fun state(nowMs: Long): ShareState` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar` | interface | `interface ShareRegistrar` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.register` | fun | `fun register(id: ShareId, expMs: Long, keys: List<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.cancel` | fun | `fun cancel(id: ShareId)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.cancelAll` | fun | `fun cancelAll()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.MAX_KEYS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite` | class | `class ShareSite(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite()` | constructor | `ShareSite(val viewer: String, token: String?, val consentHost: String, val targetId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.viewer` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.consentHost` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.targetId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.hasToken` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.consents` | fun | `fun consents(host: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.serviceReady` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.tokenText` | fun | `fun tokenText(): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.withViewer` | fun | `fun withViewer(origin: String): ShareSite` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.withToken` | fun | `fun withToken(text: String?): ShareSite` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.withConsent` | fun | `fun withConsent(on: Boolean): ShareSite` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.wipe` | fun | `fun wipe()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore` | class | `class ShareSiteStore(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore()` | constructor | `ShareSiteStore(private val file: File, private val deviceKey: SecretWrap)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.load` | fun | `fun load(targetId: String): ShareSite?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.save` | fun | `fun save(site: ShareSite)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.FILE` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareTier.kt` | `ShareTier` | enum class | `class ShareTier(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareTier.kt` | `ShareTier.number` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareTier.kt` | `ShareTier.of` | fun | `fun of(number: Int): ShareTier?` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement` | enum class | `class BackupArrangement(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement.label` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement.example` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement.of` | fun | `fun of(name: String?): BackupArrangement` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource` | data class | `class BackupSource(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource()` | constructor | `BackupSource(val key: String, val name: String, val relativePath: String, val sizeBytes: Long, val modifiedMs: Long, val dateMs: Long, val mediaId: Long, val...` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.name` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.relativePath` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.dateMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.mediaId` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.mime` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.untyped` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.width` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.height` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout` | object | `object BackupLayout` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.MAX_NAME` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.FOLDER` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.NOMEDIA` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.TEMP_SUFFIX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.folders` | fun | `fun folders(arrangement: BackupArrangement, source: BackupSource, zone: ZoneId = ZoneId.systemDefault()): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.safeSegment` | fun | `fun safeSegment(raw: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.fileName` | fun | `fun fileName(raw: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.freeName` | fun | `fun freeName(name: String, taken: (String) -> Boolean): String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.numbered` | fun | `fun numbered(name: String, n: Int): String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.tempName` | fun | `fun tempName(name: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.isTemp` | fun | `fun isTemp(name: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.path` | fun | `fun path(folders: List<String>, name: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord` | data class | `class BackupRecord(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord()` | constructor | `BackupRecord(val key: String, val sizeBytes: Long, val modifiedMs: Long, val destPath: String, val atMs: Long, val sha256: String? = null, val copyTag: Strin...` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.destPath` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.atMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.sha256` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.copyTag` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved` | data class | `class BackupRemoved(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved()` | constructor | `BackupRemoved(val key: String, val sizeBytes: Long, val modifiedMs: Long, val destPath: String, val atMs: Long, val again: Boolean = false)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved.destPath` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved.atMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRemoved.again` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip` | data class | `class BackupSkip(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip()` | constructor | `BackupSkip(val key: String, val sizeBytes: Long, val modifiedMs: Long, val reason: String, val atMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.sizeBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.reason` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.atMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.TOO_BIG` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun` | data class | `class BackupRun(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun()` | constructor | `BackupRun(val finishedMs: Long, val copied: Int, val bytes: Long, val failed: Int, val complete: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.finishedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.copied` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.bytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.failed` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.complete` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan` | data class | `class BackupPlan(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan()` | constructor | `BackupPlan(val pending: List<BackupSource>, val done: Int, val skipped: Int = 0, val missing: Int = 0, val removed: Int = 0)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.pending` | val | `List<BackupSource>` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.done` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.skipped` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.missing` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.removed` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.pendingBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlanner` | object | `object BackupPlanner` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlanner.plan` | fun | `fun plan(sources: List<BackupSource>, ledger: Map<String, BackupRecord>, skipped: Map<String, BackupSkip> = emptyMap(), isOnDrive: (BackupRecord) -> Boolean ...` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace` | sealed interface | `interface BackupSpace` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Ok` | data object | `object Ok : BackupSpace` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused` | data class | `class Refused(...) : BackupSpace` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused()` | constructor | `Refused(val needed: Long, val free: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused.needed` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused.free` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.RESERVE_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.check` | fun | `fun check(needed: Long, free: Long?): BackupSpace` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor` | interface | `interface BucketDoor` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.bucket` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.send` | fun | `fun send(call: BucketCall): HttpResponse` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.nowMs` | fun | `fun nowMs(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.adjustClock` | fun | `fun adjustClock(serverMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.cancel` | fun | `fun cancel()` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketConsent` | fun interface | `interface BucketConsent` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketConsent.allows` | fun | `fun allows(host: String, bucket: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall` | class | `class BucketCall(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall()` | constructor | `BucketCall(val method: String, val key: String?, val query: List<Pair<String, String>> = emptyList(), val headers: Map<String, String> = emptyMap(), val body...` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.method` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.key` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.query` | val | `List<Pair<String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.headers` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.body` | val | `BucketBody?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.payloadSha256` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint` | object | `object BucketEndpoint` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host` | sealed interface | `interface Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Ok` | data class | `class Ok(...) : Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Ok()` | constructor | `Ok(val host: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Ok.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Empty` | data object | `object Empty : Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.NotHttps` | data object | `object NotHttps : Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.HasPortPathOrUser` | data object | `object HasPortPathOrUser : Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.NotAName` | data object | `object NotAName : Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.AnAddress` | data object | `object AnAddress : Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.host` | fun | `fun host(text: String): Host` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.bucket` | fun | `fun bucket(text: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.prefix` | fun | `fun prefix(text: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.region` | fun | `fun region(text: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody` | class | `class BucketBody(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody()` | constructor | `BucketBody(val length: Long, val writeTo: (OutputStream) -> Unit)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody.length` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody.writeTo` | val | `(OutputStream) -> Unit` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest` | class | `class BucketRequest(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest()` | constructor | `BucketRequest(val method: String, val url: String, val headers: Map<String, String>, val body: BucketBody? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.method` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.url` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.headers` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.body` | val | `BucketBody?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketTransport` | interface | `interface BucketTransport` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketTransport.send` | fun | `fun send(request: BucketRequest): HttpResponse` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketTransport.cancelAll` | fun | `fun cancelAll()` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `RequestStopped` | class | `class RequestStopped : InterruptedIOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `RequestStopped()` | constructor | `RequestStopped()` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse` | class | `class HttpResponse(...) : Closeable` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse()` | constructor | `HttpResponse(val code: Int, private val headers: Map<String, String>, val body: InputStream?, val errorBody: ByteArray = ByteArray(0), private val onClose: (...` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.code` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.body` | val | `InputStream?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.errorBody` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.finalUrl` | var | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.header` | fun | `fun header(name: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.hasHeaderStartingWith` | fun | `fun hasHeaderStartingWith(prefix: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpTransport` | interface | `interface HttpTransport` |
| `kotlin/core/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpTransport.get` | fun | `fun get(url: String, headers: Map<String, String>): HttpResponse` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError` | sealed class | `class NetError(...) : IOException(message, cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.ConsentRequired` | class | `class ConsentRequired(...) : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.ConsentRequired()` | constructor | `ConsentRequired(val modelId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.ConsentRequired.modelId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadUrl` | class | `class BadUrl : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadUrl()` | constructor | `BadUrl()` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.InsecureUrl` | class | `class InsecureUrl(...) : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.InsecureUrl()` | constructor | `InsecureUrl(val scheme: String?)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.InsecureUrl.scheme` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HostNotAllowed` | class | `class HostNotAllowed(...) : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HostNotAllowed()` | constructor | `HostNotAllowed(val host: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HostNotAllowed.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.TooManyRedirects` | class | `class TooManyRedirects : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.TooManyRedirects()` | constructor | `TooManyRedirects()` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HttpStatus` | class | `class HttpStatus(...) : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HttpStatus()` | constructor | `HttpStatus(val code: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HttpStatus.code` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadRequestHeader` | class | `class BadRequestHeader(...) : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadRequestHeader()` | constructor | `BadRequestHeader(val header: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadRequestHeader.header` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadAnswer` | class | `class BadAnswer(...) : NetError("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadAnswer()` | constructor | `BadAnswer(val what: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadAnswer.what` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.Unreachable` | class | `class Unreachable(...) : NetError("...", cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.Unreachable()` | constructor | `Unreachable(cause: Throwable)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.CertificateDates` | class | `class CertificateDates(...) : NetError("...", cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.CertificateDates()` | constructor | `CertificateDates(cause: Throwable)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.retryable` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress` | object | `object ShareAddress` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.viewer` | fun | `fun viewer(typed: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.host` | fun | `fun host(origin: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.link` | fun | `fun link(origin: String, fragment: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.splitLink` | fun | `fun splitLink(text: String): Pair<String, String>?` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.isObjectUrl` | fun | `fun isObjectUrl(url: String, name: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor` | interface | `interface ShareDoor` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.send` | fun | `fun send(method: String, path: String, body: ByteArray? = null): ShareAnswer` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.cancel` | fun | `fun cancel()` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.TOKEN` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareConsent` | fun interface | `interface ShareConsent` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareConsent.allows` | fun | `fun allows(host: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer` | class | `class ShareAnswer(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer()` | constructor | `ShareAnswer(val code: Int, val body: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer.code` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer.body` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials` | class | `class BucketCredentials(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials()` | constructor | `BucketCredentials(val keyId: String, val secret: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials.keyId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials.secret` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4` | object | `object SigV4` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed` | class | `class Signed(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed()` | constructor | `Signed(val headers: Map<String, String>, val signedHeaders: String, val signature: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed.headers` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed.signedHeaders` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed.signature` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.sign` | fun | `fun sign(credentials: BucketCredentials, region: String, method: String, path: String, query: List<Pair<String, String>>, headers: Map<String, String>, paylo...` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned` | class | `class Presigned(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned()` | constructor | `Presigned(val url: String, val signature: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned.url` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned.signature` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.MAX_EXPIRES_S` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.presign` | fun | `fun presign(credentials: BucketCredentials, region: String, host: String, bucket: String, key: String, amzDate: String, expiresSeconds: Long): Presigned` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.UNSIGNED_PAYLOAD` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.encodePath` | fun | `fun encodePath(path: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.encodeQueryPart` | fun | `fun encodeQueryPart(s: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.canonicalQuery` | fun | `fun canonicalQuery(query: List<Pair<String, String>>): String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.sha256Hex` | fun | `fun sha256Hex(bytes: ByteArray, off: Int = 0, len: Int = bytes.size): String` |
| `kotlin/core/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.EMPTY_SHA256` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode` | class | `class RecoveryCode private constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.text` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.groups` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.lastFour` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.matchesLastFour` | fun | `fun matchesLastFour(input: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.forSpeech` | fun | `fun forSpeech(): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.deriveKey` | fun | `fun deriveKey(salt: ByteArray, info: ByteArray, length: Int): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed` | sealed interface | `interface Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.Ok` | data class | `class Ok(...) : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.Ok()` | constructor | `Ok(val code: RecoveryCode)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.Ok.code` | val | `RecoveryCode` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.WrongLength` | data class | `class WrongLength(...) : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.WrongLength()` | constructor | `WrongLength(val characters: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.WrongLength.characters` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadCharacter` | data class | `class BadCharacter(...) : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadCharacter()` | constructor | `BadCharacter(val char: Char)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadCharacter.char` | val | `Char` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadChecksum` | data object | `object BadChecksum : Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.SECRET_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.CHECK_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.LENGTH` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.GROUP_SIZE` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.ALPHABET` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.generate` | fun | `fun generate(random: SecureRandom = Rng.secure): RecoveryCode` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.parse` | fun | `fun parse(input: String): Parsed` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.normalize` | fun | `fun normalize(input: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.formatPartial` | fun | `fun formatPartial(input: String): String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway` | class | `class BucketGateway(...) : BucketDoor` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway()` | constructor | `BucketGateway(private val policy: BucketPolicy, private val transport: BucketTransport, private val consent: BucketConsent, private val credentials: () -> Bu...` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway.USER_AGENT` | const val | `(inferred)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway.allowed` | fun | `fun allowed(name: String): Boolean` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy` | class | `class BucketPolicy private constructor(...)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.host` | val | `String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.bucket` | val | `String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.hostHeader` | val | `String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.scheme` | val | `String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.check` | fun | `fun check(url: String): URI` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.forDestination` | fun | `fun forDestination(host: String, bucket: String): BucketPolicy?` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/JdkTransport.kt` | `JdkTransport` | class | `class JdkTransport @TestOnlyNetworkHook internal constructor(...) : HttpTransport, BucketTransport` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/JdkTransport.kt` | `JdkTransport()` | constructor | `JdkTransport()` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway` | class | `class ShareGateway(...) : ShareDoor` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway()` | constructor | `ShareGateway(private val policy: SharePolicy, private val transport: BucketTransport, private val consent: ShareConsent, private val token: () -> String?, pr...` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.DEADLINE_MS` | const val | `(inferred)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.OWNER_HEADER` | const val | `(inferred)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.MAX_ANSWER` | const val | `(inferred)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.MAX_BODY` | const val | `(inferred)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.allowed` | fun | `fun allowed(method: String, path: String, body: ByteArray?): Boolean` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy` | class | `class SharePolicy private constructor(...)` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.host` | val | `String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.hostHeader` | val | `String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.url` | fun | `fun url(path: String): String` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.check` | fun | `fun check(url: String): URI` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.forSite` | fun | `fun forSite(host: String): SharePolicy?` |
| `kotlin/transport-jdk/com/markfoundry/sealedbucket/net/TestOnlyNetworkHook.kt` | `TestOnlyNetworkHook` | annotation class | `class TestOnlyNetworkHook` |

## Held back (`@SealedBucketInternal`)

| file | declaration | kind | signature, or a property's type |
|---|---|---|---|
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination` | class | `class CloudDestination(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination()` | constructor | `CloudDestination(val host: String, val bucket: String, val prefix: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination.bucket` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination.prefix` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget` | class | `class BucketBackupTarget(...) : KeyedTarget` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget()` | constructor | `BucketBackupTarget(private val s3: S3Client, private val keys: CloudKeys, private val code: CloudCode, private val index: CloudIndex, private val state: Clou...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays` | data class | `class Strays(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays()` | constructor | `Strays(val segments: Int, val objects: Int, val thumbnails: Int)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays.segments` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays.objects` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays.thumbnails` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.MIN_PART` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.DEFAULT_UPLOADS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.MAX_PARTS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.MAX_PART` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.RECONCILE_EVERY_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.READ_BACK_MAX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.partSize` | fun | `fun partSize(objectLength: Long): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.generate` | fun | `fun generate(): CloudCode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `Gcm` | object | `object Gcm` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `Gcm.seal` | fun | `fun seal(key: ByteArray, plain: ByteArray, ad: ByteArray, random: SecureRandom = Rng.secure): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `Gcm.open` | fun | `fun open(key: ByteArray, sealed: ByteArray, ad: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `hkdfSha256` | fun | `fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo` | object | `object CloudRepo` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.newMaster` | fun | `fun newMaster(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.usable` | fun | `fun usable(master: ByteArray): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.check` | fun | `fun check(code: CloudCode): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.repoJson` | fun | `fun repoJson(code: CloudCode, version: Int = CloudFormat.VERSION, raisedMs: Long? = null): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.repairVersion` | fun | `fun repairVersion(marker: ByteArray?, raises: Boolean, saved: Int? = null): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo` | data class | `class Repo(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo()` | constructor | `Repo(val version: Int, val check: String?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.version` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.check` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.isFor` | fun | `fun isFor(code: CloudCode): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.accepted` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.parseRepo` | fun | `fun parseRepo(bytes: ByteArray): Repo?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.markerVersion` | fun | `fun markerVersion(bytes: ByteArray): Int?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.isNewer` | fun | `fun isNewer(bytes: ByteArray): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.wrapMaster` | fun | `fun wrapMaster(code: CloudCode, master: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.unwrapMaster` | fun | `fun unwrapMaster(code: CloudCode, keyObject: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFailure` | interface | `interface CloudFailure` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFailure.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudUnavailable` | class | `class CloudUnavailable(...) : TargetUnavailable("...", cause), CloudFailure` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudUnavailable()` | constructor | `CloudUnavailable(override val why: CloudWhy, cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFull` | class | `class CloudFull(...) : TargetFull("...", cause), CloudFailure` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFull()` | constructor | `CloudFull(cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudErrors` | object | `object CloudErrors` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudErrors.classify` | fun | `fun classify(e: IOException): IOException` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudErrors.isTransient` | fun | `fun isTransient(e: IOException): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudCryptoException` | class | `class CloudCryptoException(...) : GeneralSecurityException(message, cause)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudCryptoException()` | constructor | `CloudCryptoException(message: String, cause: Throwable? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.openMeta` | fun | `fun openMeta(ikm: ByteArray, id: ByteArray, headerAndMeta: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream` | class | `class SealingOutputStream private constructor(...) : OutputStream()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream.plainBytes` | var | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream.finishStream` | fun | `fun finishStream()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream.fresh` | fun | `fun fresh(out: OutputStream, ikm: ByteArray, kind: Int, id: ByteArray, metaJson: ByteArray?, expected: Long?): SealingOutputStream` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys` | class | `class CloudKeys(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys()` | constructor | `CloudKeys(master: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.id` | fun | `fun id(sourceKey: String, size: Long, modifiedMs: Long): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.tag` | fun | `fun tag(id: ByteArray, size: Long, modifiedMs: Long): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.stamp` | fun | `fun stamp(targetId: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.objectKey` | fun | `fun objectKey(kind: Int, id: ByteArray, salt: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.openChunk` | fun | `fun openChunk(kind: Int, id: ByteArray, header: ByteArray, plain: Long, index: Long, sealed: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.master` | fun | `fun master(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.journal` | fun | `fun journal(): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.wipe` | fun | `fun wipe()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.hex` | fun | `fun hex(bytes: ByteArray): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.fromHex` | fun | `fun fromHex(text: String): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudSeal` | object | `object CloudSeal` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudSeal.seal` | fun | `fun seal(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudSeal.open` | fun | `fun open(ikm: ByteArray, kind: Int, id: ByteArray, bytes: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer` | class | `class RangedAnswer(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer()` | constructor | `RangedAnswer(val status: Int, val contentRange: String?, val bytes: ByteArray, val etag: String? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.status` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.contentRange` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.bytes` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.etag` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `contentRangeIs` | fun | `fun contentRangeIs(header: String?, from: Long, to: Long, total: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `contentRangeStarts` | fun | `fun contentRangeStarts(header: String?, count: Int, total: Long? = null): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead` | class | `class IndexRead(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead()` | constructor | `IndexRead(val entries: List<CloudEntry>, val segments: Int, val unreadable: Int, val gaps: List<Int>, val maxSeq: Int, val duplicateSeqs: Int = 0, val strays...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.entries` | val | `List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.segments` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.unreadable` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.gaps` | val | `List<Int>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.maxSeq` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.duplicateSeqs` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.strays` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.badLines` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.deleted` | val | `List<Deleted>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.newer` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.damagedTombstones` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.raisesMarker` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.names` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.bytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.view` | val | `IndexView?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.segmentsAt` | val | `List<SegmentAt>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex` | class | `class CloudIndex(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex()` | constructor | `CloudIndex(private val s3: S3Client, private val keys: CloudKeys, private val journal: File?, private val state: CloudState = CloudState(null), private val r...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.reopen` | fun | `fun reopen()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.pendingCount` | fun | `fun pendingCount(): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.graves` | fun | `fun graves(): List<Tombstone>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.bury` | fun | `fun bury(t: Tombstone)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.add` | fun | `fun add(entry: CloudEntry)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.flush` | fun | `fun flush()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.flushRemoval` | fun | `fun flushRemoval(putBacks: List<CloudEntry>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.read` | fun | `fun read(): IndexRead` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.newTombstones` | fun | `fun newTombstones(seen: MutableSet<String>): Map<String, Long>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.drop` | fun | `fun drop(ids: Set<String>): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.readAll` | fun | `fun readAll(): List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.seed` | fun | `fun seed(ids: Collection<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.ensureIndexed` | fun | `fun ensureIndexed(entry: CloudEntry)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.segmentId` | fun | `fun segmentId(name: ByteArray): ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.segmentId` | fun | `fun segmentId(nameHex: String): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.SEGMENT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.FLUSH_EVERY` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.probe` | fun | `fun probe(s3: S3Client): Probe` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.create` | fun | `fun create(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.writeMarker` | fun | `fun writeMarker(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.open` | fun | `fun open(s3: S3Client, code: CloudCode): Opened` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds` | class | `class ContentIds private constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.size` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.unhashed` | fun | `fun unhashed(size: Long): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.holders` | fun | `fun holders(sha256: String): List<Pair<String, Long>>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder` | class | `class Builder` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder()` | constructor | `Builder()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder.addUnhashed` | fun | `fun addUnhashed(id: String, size: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder.add` | fun | `fun add(sha256: String, id: String, size: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder.build` | fun | `fun build(): ContentIds` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `DeletedRead` | class | `class DeletedRead(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `DeletedRead()` | constructor | `DeletedRead(val deleted: Map<String, Long>, val liveAt: Map<String, Long>, val segments: Set<String>, val raises: Boolean = deleted.isNotEmpty())` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `DeletedRead.deleted` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `DeletedRead.liveAt` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `DeletedRead.segments` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `DeletedRead.raises` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `ContentSource` | interface | `interface ContentSource : AutoCloseable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `ContentSource.read` | fun | `fun read(): ContentIds?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `ContentSource.fetchedBytes` | fun | `fun fetchedBytes(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `ContentSource.deleted` | fun | `fun deleted(asked: Set<String>): DeletedRead?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone` | data class | `class Tombstone(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone()` | constructor | `Tombstone(val id: String, val atMs: Long, val purgeAfterMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone.atMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone.purgeAfterMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone.toJson` | fun | `fun toJson(): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Tombstone.fromJson` | fun | `fun fromJson(line: String): Tombstone?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Deleted` | class | `class Deleted(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Deleted()` | constructor | `Deleted(val tombstone: Tombstone, val entry: CloudEntry?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Deleted.tombstone` | val | `Tombstone` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Deleted.entry` | val | `CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Deleted.heldAt` | fun | `fun heldAt(nowMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView` | class | `class IdView(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView()` | constructor | `IdView(val entry: CloudEntry?, val tombstone: Tombstone?, val latestEntryAt: Long?, val tombstones: List<Tombstone>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView.entry` | val | `CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView.tombstone` | val | `Tombstone?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView.latestEntryAt` | val | `Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView.tombstones` | val | `List<Tombstone>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView.deleted` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IdView.NONE` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2` | class | `class Segment2(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2()` | constructor | `Segment2(val seq: Int, val replaces: List<Int>, val entries: List<CloudEntry>, val tombstones: List<Tombstone>, val malformed: Int, val damagedTombstones: In...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.seq` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.replaces` | val | `List<Int>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.entries` | val | `List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.tombstones` | val | `List<Tombstone>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.malformed` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.damagedTombstones` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.newer` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `Segment2.raisesMarker` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView` | class | `class IndexView(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView()` | constructor | `IndexView(val live: List<CloudEntry>, val deleted: List<Deleted>, val unreadable: Int, val gaps: Int, val badLines: Int, val damagedTombstones: Int, val newe...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.live` | val | `List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.deleted` | val | `List<Deleted>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.unreadable` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.gaps` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.badLines` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.damagedTombstones` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.newer` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.raisesMarker` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.of` | fun | `fun of(id: String): IdView` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.paused` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.held` | fun | `fun held(nowMs: Long): List<Deleted>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.due` | fun | `fun due(nowMs: Long): List<Deleted>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.purgeable` | fun | `fun purgeable(nowMs: Long): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.holders` | fun | `fun holders(sha256: String): List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.DAY_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.parseSegment` | fun | `fun parseSegment(plain: ByteArray): Segment2?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/IndexView.kt` | `IndexView.of` | fun | `fun of(segments: List<Segment2?>): IndexView` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion` | class | `class ObjectVersion(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion()` | constructor | `ObjectVersion(val id: String?, val modifiedMs: Long, val marker: Boolean, val latest: Boolean = false)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion.id` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion.marker` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion.latest` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ObjectVersion.unversioned` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `SegmentAt` | class | `class SegmentAt(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `SegmentAt()` | constructor | `SegmentAt(val segment: Segment2, val modifiedMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `SegmentAt.segment` | val | `Segment2` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `SegmentAt.modifiedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ErasableKind` | enum class | `class ErasableKind(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `ErasableKind.folder` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `Erased` | enum class | `class Erased` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeBucket` | interface | `interface PurgeBucket` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeBucket.listed` | fun | `fun listed(kind: ErasableKind, id: String): List<ObjectVersion>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeBucket.now` | fun | `fun now(kind: ErasableKind, id: String): List<ObjectVersion>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeBucket.erase` | fun | `fun erase(kind: ErasableKind, id: String, version: String?): Erased` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeBucket.hide` | fun | `fun hide(kind: ErasableKind, id: String): Erased` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgePause` | enum class | `class PurgePause` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult` | class | `class PurgeResult(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult()` | constructor | `PurgeResult(val erased: List<String> = emptyList(), val kept: Map<String, Tombstone> = emptyMap(), val paused: PurgePause? = null, val hidden: Int = 0, val c...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult.erased` | val | `List<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult.kept` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult.paused` | val | `PurgePause?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult.hidden` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult.cannotErase` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `PurgeResult.requests` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `Purge` | object | `object Purge` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `Purge.run` | fun | `fun run(clockMs: Long?, marker: RustReaders.Marker?, view: IndexView, segments: List<SegmentAt>, bucket: PurgeBucket, already: Set<String> = emptySet(), cann...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `Purge.isId` | fun | `fun isId(id: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `Purge.name` | fun | `fun name(kind: ErasableKind, id: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `BucketPurge` | class | `class BucketPurge(...) : PurgeBucket` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `BucketPurge()` | constructor | `BucketPurge(private val s3: S3Client)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Purge.kt` | `BucketPurge.preload` | fun | `fun preload()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalAction` | enum class | `class RemovalAction` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalStep` | enum class | `class RemovalStep` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem` | class | `class RemovalItem(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem()` | constructor | `RemovalItem(val id: String, val seen: Tombstone?, var wrote: Tombstone? = null, var step: RemovalStep = RemovalStep.QUEUED, var claimed: Boolean = false, val...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem.id` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem.seen` | val | `Tombstone?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem.wrote` | var | `Tombstone?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem.step` | var | `RemovalStep` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem.claimed` | var | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalItem.holds` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow` | class | `class RemovalRow(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow()` | constructor | `RemovalRow(val rowId: Long, val action: RemovalAction, val holdDays: Int, val askedAtMs: Long, val items: MutableList<RemovalItem>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow.rowId` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow.action` | val | `RemovalAction` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow.holdDays` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow.askedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalRow.items` | val | `MutableList<RemovalItem>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue` | class | `class RemovalQueue(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue()` | constructor | `RemovalQueue(private val file: File, private val keys: CloudKeys, stamp: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.rows` | fun | `fun rows(): List<RemovalRow>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.add` | fun | `fun add(action: RemovalAction, holdDays: Int, items: List<RemovalItem>, nowMs: Long): RemovalRow?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.asked` | fun | `fun asked(ids: Collection<String>): Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.cancel` | fun | `fun cancel(rowId: Long): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.claim` | fun | `fun claim(rowId: Long, id: String, wrote: Tombstone?): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.release` | fun | `fun release(rowId: Long, id: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalQueue.settle` | fun | `fun settle(marked: Collection<Pair<Long, String>> = emptyList(), done: Collection<Pair<Long, String>> = emptyList())` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState` | class | `class RemovalState(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState()` | constructor | `RemovalState(private val file: File?, private val stamp: String? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.reopen` | fun | `fun reopen()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.keptUnder` | fun | `fun keptUnder(id: String): Tombstone?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.erased` | fun | `fun erased(): Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.cannotErase` | fun | `fun cannotErase(keyId: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.putBacks` | fun | `fun putBacks(): Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.putBack` | fun | `fun putBack(id: String, again: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalFiles.kt` | `RemovalState.record` | fun | `fun record(result: PurgeResult, stillDeleted: Map<String, Tombstone>, keyId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `SkipWhy` | enum class | `class SkipWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written` | sealed interface | `interface Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Del` | data class | `class Del(...) : Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Del()` | constructor | `Del(val tombstone: Tombstone)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Del.tombstone` | val | `Tombstone` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Entry` | data class | `class Entry(...) : Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Entry()` | constructor | `Entry(val entry: CloudEntry)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Entry.entry` | val | `CloudEntry` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Skip` | data class | `class Skip(...) : Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Skip()` | constructor | `Skip(val why: SkipWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `Written.Skip.why` | val | `SkipWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules` | object | `object RemovalRules` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.DAY_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.delete` | fun | `fun delete(x: IdView, id: String, clockMs: Long, holdDays: Int, wrote: Tombstone? = null): Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.eraseNow` | fun | `fun eraseNow(x: IdView, id: String, clockMs: Long, seen: Tombstone?, kept: Boolean): Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.PUT_BACK_MARGIN_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.inTime` | fun | `fun inTime(t: Tombstone, clockMs: Long, marginMs: Long = 0): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.putBack` | fun | `fun putBack(x: IdView, clockMs: Long, seen: Tombstone?, kept: Boolean, marginMs: Long = 0): Written` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.uploadAt` | fun | `fun uploadAt(x: IdView, phoneMs: Long, clockMs: Long?): Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.Check` | enum class | `class Check` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/RemovalRules.kt` | `RemovalRules.check` | fun | `fun check(before: Boolean, original: Int, thumb: Int, versionLeft: Boolean): Check` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalMode` | sealed interface | `interface RemovalMode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalMode.Delete` | data class | `class Delete(...) : RemovalMode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalMode.Delete()` | constructor | `Delete(val holdDays: Int = 30)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalMode.Delete.holdDays` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalMode.EraseNow` | data object | `object EraseNow : RemovalMode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalMode.PutBack` | data object | `object PutBack : RemovalMode` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked` | sealed interface | `interface Asked` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Queued` | data class | `class Queued(...) : Asked` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Queued()` | constructor | `Queued(val rowId: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Queued.rowId` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Refused` | data class | `class Refused(...) : Asked` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Refused()` | constructor | `Refused(val why: CloudWhy?, val alreadyAsked: Set<String> = emptySet())` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Refused.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Asked.Refused.alreadyAsked` | val | `Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalEnd` | enum class | `class RemovalEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun` | class | `class RemovalRun(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun()` | constructor | `RemovalRun(val end: RemovalEnd, val why: CloudWhy? = null, val marked: Int = 0, val putBack: Int = 0, val putBackElsewhere: Int = 0, val erasedElsewhere: Int...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.end` | val | `RemovalEnd` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.why` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.marked` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.putBack` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.putBackElsewhere` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.erasedElsewhere` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.erasedBefore` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.tooLate` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.nothing` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.waiting` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalRun.purge` | val | `PurgeResult?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalSettled` | interface | `interface RemovalSettled` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalSettled.deleted` | fun | `fun deleted(ids: Set<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalSettled.gone` | fun | `fun gone(ids: Set<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `RemovalSettled.None` | object | `object None : RemovalSettled` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals` | class | `class Removals(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals()` | constructor | `Removals(private val s3: S3Client, private val keys: CloudKeys, private val code: CloudCode, private val index: CloudIndex, private val state: CloudState, pr...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals.pending` | fun | `fun pending(): List<RemovalRow>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals.pendingPutBacks` | fun | `fun pendingPutBacks(): Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals.request` | fun | `fun request(ids: Collection<String>, mode: RemovalMode, seen: Map<String, Tombstone> = emptyMap()): Asked` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals.cancel` | fun | `fun cancel(rowId: Long): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals.backUpAgain` | fun | `fun backUpAgain(key: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Removals.kt` | `Removals.run` | fun | `fun run(purge: Boolean = true, stop: () -> Boolean = { false }): RemovalRun` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen` | sealed interface | `interface RemovalsOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen.Ready` | class | `class Ready(...) : RemovalsOpen, AutoCloseable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen.Ready()` | constructor | `Ready(val removals: Removals, private val closing: () -> Unit)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen.Ready.removals` | val | `Removals` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen.Cannot` | class | `class Cannot(...) : RemovalsOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.RemovalsOpen.Cannot.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.removals` | fun | `fun removals(ledger: com.markfoundry.sealedbucket.backup.BackupLedger, settled: RemovalSettled = RemovalSettled.None, stop: () -> Boolean = { false }): Remov...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader` | sealed interface | `interface Reader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready` | class | `class Ready(...) : Reader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready()` | constructor | `Ready(val reader: CloudReader, val share: ShareTools)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready.reader` | val | `CloudReader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready.share` | val | `ShareTools` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Cannot` | class | `class Cannot(...) : Reader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Cannot.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.reader` | fun | `fun reader(scope: CoroutineScope, link: () -> Link): Reader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.libraryParts` | fun | `fun libraryParts(parts: LibraryHost): LibraryParts` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error` | class | `class S3Error(...) : IOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error()` | constructor | `S3Error(val status: Int, val code: String?, val detail: String = "", val serverDateMs: Long? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.status` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.code` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.detail` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.serverDateMs` | val | `Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.retryable` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object` | class | `class S3Object(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object()` | constructor | `S3Object(val key: String, val size: Long, val modifiedMs: Long? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object.size` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object.modifiedMs` | val | `Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `BucketClock` | class | `class BucketClock(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `BucketClock()` | constructor | `BucketClock(private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 })` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `BucketClock.saw` | fun | `fun saw(dateMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `BucketClock.nowMs` | fun | `fun nowMs(): Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `BucketClock.httpDate` | fun | `fun httpDate(text: String): Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head` | class | `class S3Head(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head()` | constructor | `S3Head(val length: Long, val tag: String?, val etag: String? = null, val storageClass: String? = null, val archive: String? = null, val modifiedMs: Long? = n...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.length` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.tag` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.etag` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.storageClass` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.archive` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.modifiedMs` | val | `Long?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.standard` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload` | class | `class S3Upload(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload()` | constructor | `S3Upload(val key: String, val uploadId: String, val initiatedMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload.key` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload.uploadId` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload.initiatedMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client` | class | `class S3Client(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client()` | constructor | `S3Client(private val gateway: BucketDoor, val prefix: String, private val stop: () -> Boolean = { false }, private val sleep: (Long) -> Unit = { Thread.sleep...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.prefix` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.clock` | val | `BucketClock` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.halt` | fun | `fun halt(on: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.cancel` | fun | `fun cancel()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.failedInARow` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page` | class | `class Page @JvmOverloads constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page()` | constructor | `Page(val objects: List<S3Object>, val next: String?, val unfinished: Boolean = false)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page.objects` | val | `List<S3Object>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page.next` | val | `String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page.unfinished` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.list` | fun | `fun list(name: String, maxKeys: Int = 1000, token: String? = null): Page` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.listAll` | fun | `fun listAll(name: String): List<S3Object>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.listUploads` | fun | `fun listUploads(name: String): List<S3Upload>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.head` | fun | `fun head(name: String): S3Head?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.get` | fun | `fun get(name: String, range: LongRange? = null, limit: Int = MAX_OBJECT): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.getKeyObject` | fun | `fun getKeyObject(): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.getMarker` | fun | `fun getMarker(): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.put` | fun | `fun put(name: String, bytes: ByteArray, len: Int = bytes.size, meta: Map<String, String> = emptyMap(), sha256: String = SigV4.sha256Hex(bytes, 0, len))` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.etagsComparable` | var | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.firstBytes` | fun | `fun firstBytes(name: String, count: Int, total: Long? = null): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.getRanged` | fun | `fun getRanged(name: String, from: Long, toInclusive: Long): RangedAnswer` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.versions` | fun | `fun versions(name: String): Map<String, List<ObjectVersion>>?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.erase` | fun | `fun erase(kind: ErasableKind, id: String, versionId: String?): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.copyBack` | fun | `fun copyBack(id: String, versionId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.createUpload` | fun | `fun createUpload(name: String, meta: Map<String, String>): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.uploadPart` | fun | `fun uploadPart(name: String, uploadId: String, number: Int, bytes: ByteArray, len: Int, sha256: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.complete` | fun | `fun complete(name: String, uploadId: String, parts: List<Pair<Int, String>>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.abort` | fun | `fun abort(name: String, uploadId: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.OCTETS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.TAG_HEADER` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.REPO_FILE_LIMIT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.tag` | fun | `fun tag(xml: String, name: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.unescape` | fun | `fun unescape(s: String): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/StrictJson.kt` | `StrictJson` | object | `object StrictJson` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/StrictJson.kt` | `StrictJson.MAX_DEPTH` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/StrictJson.kt` | `StrictJson.isValid` | fun | `fun isValid(text: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Utf8.kt` | `Utf8` | object | `object Utf8` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/Utf8.kt` | `Utf8.strict` | fun | `fun strict(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost` | object | `object EngineHost` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.repository` | fun | `fun repository(host: Host, transports: () -> BucketTransport, destination: () -> Destination?): EngineRepository` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.setup` | fun | `fun setup(repository: EngineRepository, consent: BucketConsent): EngineSetup` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.ledger` | fun | `fun ledger(ledger: BackupLedger, log: CoreLog): LedgerPort` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.link` | fun | `fun link(now: () -> Link): LinkSourcePort` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.reader` | fun | `fun reader(reader: SourceReaderPort): SourceReaderPort` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.thumbnails` | fun | `fun thumbnails(maker: ThumbnailMakerPort): ThumbnailMakerPort` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.control` | fun | `fun control(control: BackupControlPort): BackupControlPort` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/engine/EngineHost.kt` | `EngineHost.notes` | fun | `fun notes(notes: RunNotesPort): RunNotesPort` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache` | object | `object ChunkCache` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.DIR` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.RESERVE_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.newFolder` | fun | `fun newFolder(root: File): File` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.sweepOnce` | fun | `fun sweepOnce(root: File)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.sweep` | fun | `fun sweep(root: File)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `RangeFetch` | fun interface | `interface RangeFetch` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `RangeFetch.fetch` | fun | `fun fetch(from: Long, toInclusive: Long): RangedAnswer` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused` | open class | `class ChunkRefused(...) : IOException(message)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused()` | constructor | `ChunkRefused(val why: OpenWhy, message: String, val refused: CloudWhy? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused.why` | val | `OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused.refused` | val | `CloudWhy?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals` | class | `class CloudOriginals(...) : OriginalOpener` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals()` | constructor | `CloudOriginals(private val reader: CloudReader, private val openRoot: File, private val sizeOf: (String) -> Long?, private val freeBytes: () -> Long, private...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.forget` | fun | `fun forget(id: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.IN_MEMORY_MAX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.SCHEME` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.MEMORY_CHUNKS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads` | class | `class BucketReads internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.list` | fun | `fun list(name: String, maxKeys: Int = 1000, token: String? = null): S3Client.Page` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.listAll` | fun | `fun listAll(name: String): List<S3Object>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.get` | fun | `fun get(name: String, limit: Int): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.getRanged` | fun | `fun getRanged(name: String, from: Long, toInclusive: Long): RangedAnswer` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.head` | fun | `fun head(name: String): S3Head?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.cancel` | fun | `fun cancel()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader()` | constructor | `CloudReader(private val makeClient: (stop: () -> Boolean, maxTries: Int) -> S3Client, private val keys: CloudKeys, private val code: CloudCode, val stamp: St...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.withKeys` | fun | `fun <T> withKeys(block: (CloudKeys) -> T): T` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.withMaster` | fun | `fun <T> withMaster(block: (ByteArray) -> T): T` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats` | class | `class IndexStats(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats()` | constructor | `IndexStats(val segments: Int, val unreadable: Int, val gaps: Int, val maxSeq: Int, val duplicateSeqs: Int, val strays: Int, val badLines: Int, val newer: Int...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.segments` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.unreadable` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.gaps` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.maxSeq` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.duplicateSeqs` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.strays` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.badLines` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.newer` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.damagedTombstones` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryContents.kt` | `LibraryContents` | class | `class LibraryContents(...) : ContentSource` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryContents.kt` | `LibraryContents()` | constructor | `LibraryContents(private val reader: CloudReader, private val index: LibraryIndex, private val log: CoreLog = CoreLog.None)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex` | class | `class LibraryIndex(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex()` | constructor | `LibraryIndex(private val reader: CloudReader, private val cache: SegmentCache, private val privateFolder: (String) -> Boolean = { false }, private val now: (...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved` | class | `class Saved(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved()` | constructor | `Saved(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved.rows` | val | `PackedRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved.health` | val | `LibraryHealth` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit` | sealed interface | `interface Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done` | class | `class Done(...) : Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done()` | constructor | `Done(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long, val stats: IndexStats)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.rows` | val | `PackedRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.health` | val | `LibraryHealth` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.stats` | val | `IndexStats` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Offline` | class | `class Offline(...) : Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Offline()` | constructor | `Offline(val saved: Saved?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Offline.saved` | val | `Saved?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered` | class | `class NeedsMetered(...) : Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered()` | constructor | `NeedsMetered(val estimateBytes: Long, val saved: Saved?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered.estimateBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered.saved` | val | `Saved?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Refused` | class | `class Refused(...) : Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Refused()` | constructor | `Refused(val why: CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Refused.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Unreachable` | class | `class Unreachable(...) : Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Unreachable()` | constructor | `Unreachable(val saved: Saved?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Unreachable.saved` | val | `Saved?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Closed` | data object | `object Closed : Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.saved` | fun | `fun saved(): Saved?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.visit` | fun | `fun visit(allowMetered: Boolean, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, partial: ((PackedRows) -> Unit)? = null): Visit` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Checked` | class | `class Checked(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Checked()` | constructor | `Checked(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Checked.rows` | val | `PackedRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Checked.health` | val | `LibraryHealth` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Checked.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.checkObjects` | fun | `fun checkObjects(allowMetered: Boolean, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): Checked?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.entry` | fun | `fun entry(id: String): CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.entryOrThrow` | fun | `fun entryOrThrow(id: String): CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.olderCopies` | fun | `fun olderCopies(id: String): List<CloudEntry>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.contents` | fun | `fun contents(): ContentIds?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.deleted` | fun | `fun deleted(): Map<String, Tombstone>?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.readWhole` | fun | `fun readWhole(): Boolean?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.format2Lines` | fun | `fun format2Lines(): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.fetchedBytes` | fun | `fun fetchedBytes(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.segmentNames` | fun | `fun segmentNames(): Set<String>?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.LANES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.MAX_HEADS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.IN_MEMORY_MAX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `LibraryRestoreList` | class | `class LibraryRestoreList(...) : RestoreList` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `LibraryRestoreList()` | constructor | `LibraryRestoreList(private val index: LibraryIndex, private val allowMetered: Boolean)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `ListUnreachable` | class | `class ListUnreachable(...) : IOException("...")` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `ListUnreachable()` | constructor | `ListUnreachable(val why: OpenWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `ListUnreachable.why` | val | `OpenWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen` | sealed interface | `interface LibraryOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready` | class | `class Ready(...) : LibraryOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready()` | constructor | `Ready(val reader: CloudReader, val share: ShareTools? = null)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready.reader` | val | `CloudReader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready.share` | val | `ShareTools?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Cannot` | class | `class Cannot(...) : LibraryOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Cannot.why` | val | `CloudWhy` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts` | interface | `interface LibraryParts` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.open` | fun | `fun open(scope: CoroutineScope): LibraryOpen` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.index` | fun | `fun index(reader: CloudReader): LibraryIndex` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.thumbs` | fun | `fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.originals` | fun | `fun originals(reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.match` | fun | `fun match(reader: CloudReader): LocalMatch?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.forgetSaved` | fun | `fun forgetSaved()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.clearSavedCopies` | fun | `fun clearSavedCopies()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.shareList` | fun | `fun shareList(keys: CloudKeys, stamp: String): ShareList?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit()` | constructor | `LibraryVisit(private val parts: LibraryParts, private val log: CoreLog = CoreLog.None, private val now: () -> Long = System::currentTimeMillis)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.deleted` | fun | `fun deleted(): Map<String, com.markfoundry.sealedbucket.backup.cloud.Tombstone>?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.WARM_ID` | val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PackedRows.kt` | `PackedRows` | class | `class PackedRows internal constructor(...) : LibraryRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PackedRows.kt` | `PackedRows.withOnPhone` | fun | `fun withOnPhone(onPhone: Collection<String>): PackedRows` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PackedRows.kt` | `PackedRows.memoryBytes` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `LocalCopies` | fun interface | `interface LocalCopies` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `LocalCopies.uriOf` | fun | `fun uriOf(id: String): String?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone` | class | `class SessionPhone(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone()` | constructor | `SessionPhone(phone: () -> PhoneSide, private val records: () -> Map<String, BackupRecord>, idOf: (BackupSource) -> String, private val address: (BackupSource...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone.copies` | val | `LocalCopies` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone.match` | fun | `fun match(): LocalMatch?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone.FRESH_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore` | class | `class SealedStore(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore()` | constructor | `SealedStore(private val root: File, private val stamp: String, private val capBytes: () -> Long, private val freeBytes: () -> Long, private val now: () -> Lo...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.head` | fun | `fun head(id: String, objectLength: Long): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.hasHead` | fun | `fun hasHead(id: String, objectLength: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.has` | fun | `fun has(id: String, index: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.chunk` | fun | `fun chunk(id: String, index: Long): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.putHead` | fun | `fun putHead(id: String, head: ByteArray, objectLength: Long, takenMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.putChunk` | fun | `fun putChunk(id: String, index: Long, sealed: ByteArray, offset: Int, length: Int): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.dropChunk` | fun | `fun dropChunk(id: String, index: Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.dropChunk` | fun | `fun dropChunk(id: String, index: Long, header: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.forget` | fun | `fun forget(id: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.open` | fun | `fun open(id: String): AutoCloseable` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sweep` | fun | `fun sweep()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.saved` | fun | `fun saved(): SavedCopies` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sweptSaved` | fun | `fun sweptSaved(): SavedCopies` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.DIR` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.INDEX` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sealedLength` | fun | `fun sealedLength(objectLength: Long, index: Long): Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.of` | fun | `fun of(root: File, stamp: String, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis, log: CoreLog = CoreLog.None): Sea...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.dropOthers` | fun | `fun dropOthers(root: File, stamp: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sweepAll` | fun | `fun sweepAll(root: File, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.savedOf` | fun | `fun savedOf(root: File, stamp: String, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis): SavedCopies` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.clearAll` | fun | `fun clearAll(root: File)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.forgetAll` | fun | `fun forgetAll(root: File)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache` | class | `class SegmentCache(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache()` | constructor | `SegmentCache(private val root: File, private val stamp: String, private val log: CoreLog = CoreLog.None, private val freeBytes: () -> Long)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest` | class | `class Manifest(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest()` | constructor | `Manifest(val names: List<Pair<String, Long>>, val strays: Int, val savedAtMs: Long, val cut: Boolean = false, val tooBig: Map<String, Long> = emptyMap(), val...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.names` | val | `List<Pair<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.strays` | val | `Int` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.savedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.cut` | val | `Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.tooBig` | val | `Map<String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.unlistedAtMs` | val | `Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.read` | fun | `fun read(name: String): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.has` | fun | `fun has(name: String, size: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.save` | fun | `fun save(name: String, bytes: ByteArray): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.saved` | fun | `fun saved(): Set<String>` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.bytes` | fun | `fun bytes(): Long` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.retain` | fun | `fun retain(listed: Map<String, Long>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.drop` | fun | `fun drop(name: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.head` | fun | `fun head(id: String): ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.saveHead` | fun | `fun saveHead(id: String, bytes: ByteArray): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.retainHeads` | fun | `fun retainHeads(ids: Set<String>)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.noteUnlisted` | fun | `fun noteUnlisted(atMs: Long): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.manifest` | fun | `fun manifest(): Manifest?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.remember` | fun | `fun remember(manifest: Manifest): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.ROOT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.MAX_SEGMENT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.MIN_FREE_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.forget` | fun | `fun forget(root: File)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore` | class | `class ThumbStore(...) : ThumbSource` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore()` | constructor | `ThumbStore(private val reader: CloudReader, private val root: File, private val capBytes: Long = CAP_BYTES, private val freeBytes: () -> Long, private val no...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.forget` | fun | `fun forget(id: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.clear` | fun | `fun clear()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.DIR` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.CAP_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.TRIM_TO_PERCENT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.MAX_SEALED` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.MIN_FREE_BYTES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.LANES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.METERED_LANES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.RECENT` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.forget` | fun | `fun forget(root: File)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `How` | enum class | `class How` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch` | class | `class LocalMatch(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch()` | constructor | `LocalMatch(private val phone: PhoneSide, records: Map<String, BackupRecord>, private val idOf: (BackupSource) -> String, private val cap: Int = CANDIDATES)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.isHereCheaply` | fun | `fun isHereCheaply(id: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.place` | fun | `fun place(entry: CloudEntry, byContent: Boolean): PhonePlace` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.find` | fun | `fun find(entry: CloudEntry): Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.matchDownloaded` | fun | `fun matchDownloaded(entry: CloudEntry, sha256: String): Found` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.recorded` | fun | `fun recorded(record: BackupRecord)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.CANDIDATES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.TRIES` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `ChunkBucket` | class | `class ChunkBucket(...) : BucketReader` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `ChunkBucket()` | constructor | `ChunkBucket(private val reader: CloudReader, private val reads: BucketReads = reader.reads)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `ChunkBucket.idOf` | fun | `fun idOf(source: BackupSource): String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreList.kt` | `RestoreList` | fun interface | `interface RestoreList` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreList.kt` | `RestoreList.entry` | fun | `fun entry(id: String): CloudEntry?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreList.kt` | `RestoreList.deleted` | fun | `fun deleted(id: String): Boolean` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar()` | constructor | `ServiceRegistrar(private val gateway: ShareDoor, private val log: CoreLog = CoreLog.None)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning` | class | `class ShareSigning(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning()` | constructor | `ShareSigning(val credentials: BucketCredentials, val region: String, val host: String, val bucket: String, val prefix: String)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.credentials` | val | `BucketCredentials` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.region` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.host` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.bucket` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.prefix` | val | `String` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools` | class | `class ShareTools(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools()` | constructor | `ShareTools(val writer: ShareWriter, val signing: ShareSigning)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools.writer` | val | `ShareWriter` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools.signing` | val | `ShareSigning` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareWriter` | fun interface | `interface ShareWriter` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareWriter.put` | fun | `fun put(name: String, bytes: ByteArray)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator` | class | `class ShareCreator(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator()` | constructor | `ShareCreator(private val reader: CloudReader, private val writer: ShareWriter, private val signing: ShareSigning, private val registrar: ShareRegistrar?, pri...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator.create` | fun | `fun create(request: ShareRequest, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): ShareCreated` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator.fallBack` | fun | `fun fallBack(failed: ShareRegistrationFailed, request: ShareRequest, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }...` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator.CANCEL_WAIT_MS` | const val | `(inferred)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders` | sealed interface | `interface ItemHeaders` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts` | class | `class Salts(...) : ItemHeaders` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts()` | constructor | `Salts(val original: ByteArray, val thumb: ByteArray?)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts.original` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts.thumb` | val | `ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Missing` | data object | `object Missing : ItemHeaders` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Damaged` | data object | `object Damaged : ItemHeaders` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys` | class | `class ItemKeys internal constructor(...)` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys.original` | val | `ByteArray` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys.thumb` | val | `ByteArray?` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys.wipe` | fun | `fun wipe()` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList()` | constructor | `ShareList(private val file: File, private val keys: CloudKeys, stamp: String, private val sync: (FileOutputStream) -> Unit = { it.fd.sync() })` |
| `kotlin/core/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.add` | fun | `fun add(record: ShareRecord)` |
