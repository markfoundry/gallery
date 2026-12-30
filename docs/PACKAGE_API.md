# The cloud package's API, as its sources declare it

Made by `python3 -I -B tools/package-api/package_api.py --write` from the main sources of `cloudcore/` and `cloudcore-jdk/`: do not
edit it by hand (`--check` fails when it is out of date). It records what is public now, so that the host facade (split step 8) is
designed from facts. It is not that design.

- **What a host may call**: every declaration that is public all the way out and does not carry `@SealedBucketInternal`.
- **Held back**: public declarations marked `@SealedBucketInternal`. They are public only so that the package's other module, its
  tests and its fixtures can use them; a host app cannot opt in (`OptInGuardTest`).
- Left out: `internal`, `private` and `protected` declarations, anything inside a function body, and overrides (the declaration they
  override is listed where it is the package's). A constructor row is one a host can call; a property row of a class with a
  constructor list is one of its `val`/`var` parameters, and a property row shows its type only. A string in a signature reads `"..."`.

1259 declarations a host may call (1232 in `cloudcore`, 27 in `cloudcore-jdk`); 393 held back.

## What a host may call

| file | declaration | kind | signature, or a property's type |
|---|---|---|---|
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress` | data class | `class BackupProgress(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress()` | constructor | `BackupProgress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long, val current: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.done` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.total` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.bytesDone` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.bytesTotal` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupProgress.current` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl` | class | `class BackupControl(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl()` | constructor | `BackupControl(val stop: () -> Boolean = { false }, val progress: (BackupProgress) -> Unit = {}, val hold: () -> Boolean = { false }, val between: () -> Boole...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.stop` | val | `() -> Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.progress` | val | `(BackupProgress) -> Unit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.hold` | val | `() -> Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.between` | val | `() -> Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.pausedFor` | val | `() -> PauseKind?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupControl.notes` | val | `BackupRunNotes` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd` | sealed interface | `interface BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Complete` | data object | `object Complete : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Stopped` | data object | `object Stopped : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused` | data class | `class Refused(...) : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused()` | constructor | `Refused(val needed: Long, val free: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused.needed` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Refused.free` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.DriveFull` | data object | `object DriveFull : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Unavailable` | data object | `object Unavailable : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.NoAccess` | data object | `object NoAccess : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Held` | data object | `object Held : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.PhoneFull` | data object | `object PhoneFull : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.ReadOnly` | data object | `object ReadOnly : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.NoLibraryAccess` | data object | `object NoLibraryAccess : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Cloud` | data class | `class Cloud(...) : BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Cloud()` | constructor | `Cloud(val why: com.markfoundry.sealedbucket.backup.cloud.CloudWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEnd.Cloud.why` | val | `com.markfoundry.sealedbucket.backup.cloud.CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult` | data class | `class BackupResult(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult()` | constructor | `BackupResult(val end: BackupEnd, val copied: Int, val alreadyThere: Int, val failed: Int, val bytes: Long, val remaining: Int, val skipped: Int = 0, val lost...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.end` | val | `BackupEnd` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.copied` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.alreadyThere` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.failed` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.bytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.remaining` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.skipped` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.lost` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.damaged` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.duplicates` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupResult.duplicateBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEngine` | class | `class BackupEngine(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEngine()` | constructor | `BackupEngine(private val target: BackupTarget, private val ledger: BackupLedger, private val reader: SourceReader, private val arrangement: BackupArrangement...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupEngine.kt` | `BackupEngine.run` | fun | `fun run(sources: List<BackupSource>, control: BackupControl = BackupControl()): BackupResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish` | data class | `class BackupFinish(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish()` | constructor | `BackupFinish(val result: BackupResult, val atMs: Long, val freeAtEnd: Long? = null, val seen: Boolean = false, val target: String = "")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.result` | val | `BackupResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.atMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.freeAtEnd` | val | `Long?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.seen` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.target` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinish.shownIfWrittenAt` | fun | `fun BackupFinish.shownIfWrittenAt(atMs: Long): BackupFinish?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinishCodec` | object | `object BackupFinishCodec` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinishCodec.encode` | fun | `fun encode(f: BackupFinish): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupFinishCodec.decode` | fun | `fun decode(json: String, target: String = ""): BackupFinish?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings` | object | `object BackupEndings` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.toShow` | fun | `fun toShow(result: BackupResult, cancelledByUser: Boolean): BackupResult?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.CLOUD_RETRY_MINUTES` | val | `List<Long>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.CLOUD_RETRIES` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.unreachableAfter` | fun | `fun unreachableAfter(before: Int, result: BackupResult): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.RunAfter` | enum class | `class RunAfter` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.afterRun` | fun | `fun afterRun(result: BackupResult, retryIn: Long?, changed: Boolean, stopped: Boolean, queue: (Long) -> Boolean): RunAfter` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.unreachableToKeep` | fun | `fun unreachableToKeep(result: BackupResult, count: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupOutcome.kt` | `BackupEndings.cloudRetryMinutes` | fun | `fun cloudRetryMinutes(result: BackupResult, unreachable: Int): Long?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes` | interface | `interface BackupRunNotes` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.planned` | fun | `fun planned(files: Int, bytes: Long, uploads: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.heartbeat` | fun | `fun heartbeat(done: Int, total: Int, bytesDone: Long, inFlight: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.paused` | fun | `fun paused(kind: PauseKind?, held: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.fileEnded` | fun | `fun fileEnded(id: Long, sizeBytes: Long, seconds: Long, outcome: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_COPIED` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_ALREADY` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_FAILED` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_TOO_BIG` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_STOPPED` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.FILE_ERROR` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunNotes.kt` | `BackupRunNotes.None` | object | `object None : BackupRunNotes` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning` | class | `class BackupRunning` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning()` | constructor | `BackupRunning()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.enter` | fun | `fun enter()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.tryEnter` | fun | `fun tryEnter(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.exit` | fun | `fun exit()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.awaitIdle` | fun | `fun awaitIdle(timeoutMs: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupRunning.kt` | `BackupRunning.global` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry` | data class | `class TargetEntry(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry()` | constructor | `TargetEntry(val name: String, val sizeBytes: Long, val modifiedMs: Long, val isDir: Boolean, val ref: String? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.name` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.isDir` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetEntry.ref` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetUnavailable` | open class | `class TargetUnavailable(...) : IOException(message, cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetUnavailable()` | constructor | `TargetUnavailable(message: String, cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `CommitInterrupted` | class | `class CommitInterrupted : IOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `CommitInterrupted()` | constructor | `CommitInterrupted()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFull` | open class | `class TargetFull(...) : IOException(message, cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFull()` | constructor | `TargetFull(message: String, cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetReadOnly` | class | `class TargetReadOnly(...) : IOException(message, cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetReadOnly()` | constructor | `TargetReadOnly(message: String, cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFileTooBig` | class | `class TargetFileTooBig(...) : IOException(message, cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFileTooBig()` | constructor | `TargetFileTooBig(message: String, cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFull` | class | `class LedgerFull(...) : RuntimeException("...", cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `LedgerFull()` | constructor | `LedgerFull(cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget` | interface | `interface BackupTarget` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.keepsModifiedTime` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.preflight` | fun | `fun preflight()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.freeBytes` | fun | `fun freeBytes(): Long?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.list` | fun | `fun list(dir: List<String>): List<TargetEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.open` | fun | `fun open(dir: List<String>, entry: TargetEntry): InputStream?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.startFile` | fun | `fun startFile(dir: List<String>, tempName: String): TargetFile` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTarget.delete` | fun | `fun delete(dir: List<String>, name: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile` | interface | `interface TargetFile` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.output` | val | `OutputStream` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.finish` | fun | `fun finish(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.readBack` | fun | `fun readBack(): InputStream?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.checkedByTarget` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.interruptWhen` | fun | `fun interruptWhen(stop: () -> Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.commit` | fun | `fun commit(name: String, modifiedMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `TargetFile.discard` | fun | `fun discard()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget` | interface | `interface KeyedTarget : BackupTarget` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.startFile` | fun | `fun startFile(source: BackupSource): TargetFile` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.alreadyHas` | fun | `fun alreadyHas(source: BackupSource): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.pathFor` | fun | `fun pathFor(source: BackupSource): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.prepare` | fun | `fun prepare(ledgerRows: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.needsReplan` | fun | `fun needsReplan(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.isThere` | fun | `fun isThere(record: BackupRecord): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.planned` | fun | `fun planned(pending: Int, ledgerRows: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.lostCount` | fun | `fun lostCount(): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.damagedCount` | fun | `fun damagedCount(): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.finishRun` | fun | `fun finishRun()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.noteEnd` | fun | `fun noteEnd(result: BackupResult): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.release` | fun | `fun release()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.uploadsAtOnce` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.uploadMemory` | fun | `fun uploadMemory(source: BackupSource): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.uploadMemoryBudget` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.readContents` | fun | `fun readContents(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.holderOf` | fun | `fun holderOf(source: BackupSource, sha256: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `KeyedTarget.halt` | fun | `fun halt(on: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `SourceReader` | fun interface | `interface SourceReader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `SourceReader.open` | fun | `fun open(source: BackupSource): InputStream?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `SourceReader.stat` | fun | `fun stat(source: BackupSource): FileStat?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat` | data class | `class FileStat(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat()` | constructor | `FileStat(val sizeBytes: Long, val modifiedMs: Long, val generation: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `FileStat.generation` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger` | interface | `interface BackupLedger` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.records` | fun | `fun records(target: String): Map<String, BackupRecord>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.record` | fun | `fun record(target: String, record: BackupRecord)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.lastRun` | fun | `fun lastRun(target: String): BackupRun?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.setLastRun` | fun | `fun setLastRun(target: String, run: BackupRun)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.skipped` | fun | `fun skipped(target: String): Map<String, BackupSkip>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.skip` | fun | `fun skip(target: String, skip: BackupSkip)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.lastFinish` | fun | `fun lastFinish(target: String): BackupFinish?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.setFinish` | fun | `fun setFinish(target: String, finish: BackupFinish)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.markFinishShown` | fun | `fun markFinishShown(target: String, atMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.hasRoom` | fun | `fun hasRoom(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.clear` | fun | `fun clear(target: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupLedger.forget` | fun | `fun forget(target: String, key: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTargetIds` | object | `object BackupTargetIds` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTargetIds.saf` | fun | `fun saf(tree: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/BackupTarget.kt` | `BackupTargetIds.cloud` | fun | `fun cloud(host: String, bucket: String, prefix: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/DrivePresence.kt` | `DrivePresence` | class | `class DrivePresence(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/DrivePresence.kt` | `DrivePresence()` | constructor | `DrivePresence(private val target: BackupTarget)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/DrivePresence.kt` | `DrivePresence.isThere` | fun | `fun isThere(r: BackupRecord): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/PauseKind.kt` | `PauseKind` | enum class | `class PauseKind` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots` | class | `class UploadSlots internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.add` | fun | `fun add(index: Int, size: Long, memory: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.putBack` | fun | `fun putBack(index: Int, size: Long, memory: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.take` | fun | `fun take(): Int?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.ended` | fun | `fun ended(index: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.MAX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/UploadSlots.kt` | `UploadSlots.SMALL_BELOW` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `ThumbnailMaker` | fun interface | `interface ThumbnailMaker` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `ThumbnailMaker.make` | fun | `fun make(source: BackupSource): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup` | class | `class BucketSetup internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup()` | constructor | `BucketSetup(host: Host)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup.formatUsable` | fun | `fun formatUsable(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `BucketSetup.attempt` | fun | `fun attempt(to: Destination, credentials: BucketCredentials, stop: () -> Boolean): SetupAttempt?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt` | class | `class SetupAttempt internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.destination` | val | `Destination` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.cancel` | fun | `fun cancel()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.probe` | fun | `fun probe(): CloudSetup.Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.newKeys` | fun | `fun newKeys(): SetupKeys` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.create` | fun | `fun create(keys: SetupKeys, live: () -> Boolean = { true }): CloudSetup.Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.open` | fun | `fun open(code: CloudCode): Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.writeMarker` | fun | `fun writeMarker(keys: SetupKeys, live: () -> Boolean = { true }): CloudSetup.Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.heldBefore` | fun | `fun heldBefore(keys: SetupKeys): Held` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.keep` | fun | `fun keep(keys: SetupKeys)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened` | sealed interface | `interface Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Ok` | class | `class Ok(...) : Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Ok()` | constructor | `Ok(val keys: SetupKeys)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Ok.keys` | val | `SetupKeys` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.WrongCode` | data object | `object WrongCode : Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed` | class | `class Failed(...) : Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed.why` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Opened.Failed.cause` | val | `IOException` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupAttempt.Held` | enum class | `class Held` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys` | class | `class SetupKeys internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.code` | val | `CloudCode` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.usable` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.copy` | fun | `fun copy(): SetupKeys?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketSetup.kt` | `SetupKeys.discard` | fun | `fun discard()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode` | class | `class CloudCode private constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.groups` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.text` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.lastFour` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.matchesLastFour` | fun | `fun matchesLastFour(input: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.forSpeech` | fun | `fun forSpeech(): List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.copy` | fun | `fun copy(): CloudCode` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.wipe` | fun | `fun wipe()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed` | sealed interface | `interface Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.Ok` | data class | `class Ok(...) : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.Ok()` | constructor | `Ok(val code: CloudCode)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.Ok.code` | val | `CloudCode` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.WrongLength` | data class | `class WrongLength(...) : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.WrongLength()` | constructor | `WrongLength(val characters: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.WrongLength.characters` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadCharacter` | data class | `class BadCharacter(...) : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadCharacter()` | constructor | `BadCharacter(val char: Char)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadCharacter.char` | val | `Char` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.BadChecksum` | data object | `object BadChecksum : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.Parsed.VaultCode` | data object | `object VaultCode : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.SECRET_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.normalize` | fun | `fun normalize(input: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.parse` | fun | `fun parse(input: String): Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.formatPartial` | fun | `fun formatPartial(input: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.normalizeTyped` | fun | `fun normalizeTyped(input: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry` | data class | `class CloudEntry(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry()` | constructor | `CloudEntry(val id: String, val name: String, val folder: String, val mime: String, val size: Long, val modifiedMs: Long, val takenMs: Long, val width: Int, v...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.name` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.folder` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.mime` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.takenMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.width` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.height` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.privateFolder` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.sha256` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.thumbnail` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.atMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.rebuilt` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.toJson` | fun | `fun toJson(withHash: Boolean = true): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.blockJson` | fun | `fun blockJson(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.MAX_BLOCK_JSON` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line` | sealed interface | `interface Line` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Entry` | class | `class Entry(...) : Line` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Entry()` | constructor | `Entry(val entry: CloudEntry)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Entry.entry` | val | `CloudEntry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Newer` | data object | `object Newer : Line` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Line.Malformed` | data object | `object Malformed : Line` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.parseLine` | fun | `fun parseLine(line: String): Line` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.fromJson` | fun | `fun fromJson(line: String): CloudEntry?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.lines` | fun | `fun lines(entries: List<CloudEntry>): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.parseLines` | fun | `fun parseLines(plain: ByteArray): List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.segment` | fun | `fun segment(seq: Int, entries: List<CloudEntry>, replaces: List<Int> = emptyList()): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment` | class | `class Segment(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment()` | constructor | `Segment(val seq: Int, val replaces: List<Int>, val entries: List<CloudEntry>, val malformed: Int = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.seq` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.replaces` | val | `List<Int>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.entries` | val | `List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.Segment.malformed` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.parseSegment` | fun | `fun parseSegment(plain: ByteArray): Segment?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudEntry.merge` | fun | `fun merge(all: List<CloudEntry>): List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudWhy` | enum class | `class CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat` | object | `object CloudFormat` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.VERSION` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_ORIGINAL` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_THUMB` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_INDEX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_KEY` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.KIND_SHARE` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.HEADER` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.SALT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.TAG` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.META_PLAIN` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.META_BLOCK` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.ID_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.NO_ID` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.TOP_NAMES` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.prefixClashes` | fun | `fun prefixClashes(prefix: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkLog2` | fun | `fun chunkLog2(kind: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkSize` | fun | `fun chunkSize(kind: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.dataStart` | fun | `fun dataStart(kind: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkCount` | fun | `fun chunkCount(plain: Long, chunk: Int): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.objectLength` | fun | `fun objectLength(kind: Int, plain: Long): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.plainLength` | fun | `fun plainLength(kind: Int, length: Long): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.chunkStart` | fun | `fun chunkStart(kind: Int, index: Long): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.header` | fun | `fun header(kind: Int, salt: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.parseHeader` | fun | `fun parseHeader(header: ByteArray, expectedKind: Int): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets` | class | `class CloudSecrets(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets()` | constructor | `CloudSecrets(private val file: File, private val deviceKey: SecretWrap)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved` | class | `class Saved(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved()` | constructor | `Saved(val keyId: String, val secret: String, val code: CloudCode, val master: ByteArray, val targetId: String = "")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.keyId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.secret` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.code` | val | `CloudCode` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.master` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.Saved.targetId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.exists` | fun | `fun exists(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.save` | fun | `fun save(keyId: String, secret: String, code: CloudCode, master: ByteArray, targetId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.load` | fun | `fun load(): Saved?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSecrets.kt` | `CloudSecrets.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup` | object | `object CloudSetup` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe` | sealed interface | `interface Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.New` | data object | `object New : Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Existing` | data class | `class Existing(...) : Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Existing()` | constructor | `Existing(val check: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Existing.check` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Partial` | data object | `object Partial : Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.NotEmpty` | data object | `object NotEmpty : Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed` | data class | `class Failed(...) : Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed.why` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Probe.Failed.cause` | val | `IOException` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created` | sealed interface | `interface Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Done` | data object | `object Done : Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed` | data class | `class Failed(...) : Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed.why` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Failed.cause` | val | `IOException` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Occupied` | data object | `object Occupied : Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.Cancelled` | data object | `object Cancelled : Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Created.EmptyKey` | data object | `object EmptyKey : Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened` | sealed interface | `interface Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Ok` | class | `class Ok(...) : Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Ok()` | constructor | `Ok(val master: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Ok.master` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.WrongCode` | data object | `object WrongCode : Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed` | data class | `class Failed(...) : Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed()` | constructor | `Failed(val why: CloudWhy?, val cause: IOException)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed.why` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.Opened.Failed.cause` | val | `IOException` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState` | class | `class CloudState(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState()` | constructor | `CloudState(private val file: File?, private val stamp: String? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.add` | fun | `fun add(name: String, uploadId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.remove` | fun | `fun remove(name: String, uploadId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.all` | fun | `fun all(): List<Pair<String, String>>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.abortFailed` | fun | `fun abortFailed(name: String, uploadId: String): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.reconciledAtMs` | fun | `fun reconciledAtMs(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setReconciled` | fun | `fun setReconciled(atMs: Long, nextSeq: Int, newLost: Collection<String>, newDamaged: Int, done: Boolean = true, adoptedUpTo: String = "")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.adoptedUpTo` | fun | `fun adoptedUpTo(): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.restartSequence` | fun | `fun restartSequence()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.clearReconciled` | fun | `fun clearReconciled()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.lostIds` | fun | `fun lostIds(): Set<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.damagedSegments` | fun | `fun damagedSegments(): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setLoss` | fun | `fun setLoss(ids: Collection<String>, damagedSegments: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.nextSeq` | fun | `fun nextSeq(): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.seqKnown` | fun | `fun seqKnown(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setNextSeq` | fun | `fun setNextSeq(n: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.unreachableRuns` | fun | `fun unreachableRuns(): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudState.kt` | `CloudState.setUnreachableRuns` | fun | `fun setUnreachableRuns(runs: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog` | interface | `interface CoreLog` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.d` | fun | `fun d(tag: String, message: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.i` | fun | `fun i(tag: String, message: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.w` | fun | `fun w(tag: String, message: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CoreLog.kt` | `CoreLog.None` | object | `object None : CoreLog` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint` | data class | `class Fingerprint(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint()` | constructor | `Fingerprint(val size: Long, val sha256: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.sha256` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.of` | fun | `fun of(file: File): Fingerprint` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Fingerprint.kt` | `Fingerprint.of` | fun | `fun of(input: InputStream, each: ((ByteArray, Int) -> Unit)? = null): Fingerprint` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination` | data class | `class Destination(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination()` | constructor | `Destination(val host: String, val bucket: String, val prefix: String, val region: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.bucket` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.prefix` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.region` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Destination.targetId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `BucketDoors` | fun interface | `interface BucketDoors` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `BucketDoors.open` | fun | `fun open(to: Destination, credentials: () -> BucketCredentials): BucketDoor?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host` | class | `class Host(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host()` | constructor | `Host(val keep: File, val cache: File, val wrap: SecretWrap, val doors: BucketDoors, val consent: BucketConsent, val log: CoreLog = CoreLog.None)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.keep` | val | `File` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.cache` | val | `File` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.wrap` | val | `SecretWrap` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.doors` | val | `BucketDoors` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.consent` | val | `BucketConsent` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Host.kt` | `Host.log` | val | `CoreLog` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost` | class | `class LibraryHost(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost()` | constructor | `LibraryHost(val link: () -> Link, val phone: () -> PhoneSide, val ledger: BackupLedger, val uriOf: (BackupSource) -> String, val privateFolder: (String) -> B...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.link` | val | `() -> Link` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.phone` | val | `() -> PhoneSide` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.ledger` | val | `BackupLedger` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.uriOf` | val | `(BackupSource) -> String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.privateFolder` | val | `(String) -> Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/LibraryHost.kt` | `LibraryHost.savedCap` | val | `() -> Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts` | class | `class BackupParts(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts()` | constructor | `BackupParts(val thumbnails: ThumbnailMaker, val isPrivate: (BackupSource) -> Boolean, val link: () -> Link)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts.thumbnails` | val | `ThumbnailMaker` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts.isPrivate` | val | `(BackupSource) -> Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupParts.link` | val | `() -> Link` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions` | class | `class BackupOptions(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions()` | constructor | `BackupOptions(val uploads: Int = BucketBackupTarget.DEFAULT_UPLOADS, val skipDuplicates: Boolean = true)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions.uploads` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `BackupOptions.skipDuplicates` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository` | class | `class Repository internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository()` | constructor | `Repository(host: Host, destination: () -> Destination?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target` | sealed interface | `interface Target` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Ready` | class | `class Ready(...) : Target` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Ready()` | constructor | `Ready(val target: KeyedTarget)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Ready.target` | val | `KeyedTarget` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Cannot` | class | `class Cannot(...) : Target` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Target.Cannot.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.formatUsable` | fun | `fun formatUsable(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.canForgetKeys` | fun | `fun canForgetKeys(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.cannotStart` | fun | `fun cannotStart(): CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.links` | fun | `fun links(doors: ShareDoors): ShareLinks` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.stamp` | fun | `fun stamp(): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.restore` | fun | `fun restore(parts: LibraryHost): RestoreJob` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.backupTarget` | fun | `fun backupTarget(parts: BackupParts, options: BackupOptions = BackupOptions(), stop: () -> Boolean): Target` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.library` | fun | `fun library(parts: LibraryHost): LibraryVisit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.savedCopies` | fun | `fun savedCopies(cap: () -> Long): SavedCopies` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.sweepSaved` | fun | `fun sweepSaved(cap: () -> Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.sweepOpen` | fun | `fun sweepOpen(cap: () -> Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.clearSavedCopies` | fun | `fun clearSavedCopies()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.clearSaved` | fun | `fun clearSaved()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.forgetKeys` | fun | `fun forgetKeys(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.forgetLocal` | fun | `fun forgetLocal(phone: PhoneSide)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/SealedBucketInternal.kt` | `SealedBucketInternal` | annotation class | `class SealedBucketInternal` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/SecretWrap.kt` | `SecretWrap` | interface | `interface SecretWrap` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/SecretWrap.kt` | `SecretWrap.seal` | fun | `fun seal(plain: ByteArray, ad: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/SecretWrap.kt` | `SecretWrap.open` | fun | `fun open(sealed: ByteArray, ad: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareDoors` | fun interface | `interface ShareDoors` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareDoors.open` | fun | `fun open(host: String, consent: ShareConsent, token: () -> String?): ShareDoor?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks` | class | `class ShareLinks internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.site` | fun | `fun site(): ShareSite?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.saveSite` | fun | `fun saveSite(site: ShareSite)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.list` | fun | `fun <T> list(block: (ShareList) -> T): T?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.liveCount` | fun | `fun liveCount(nowMs: Long): Int?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.service` | fun | `fun service(): ServiceRegistrar?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ShareLinks.kt` | `ShareLinks.forget` | fun | `fun forget()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy` | object | `object CachePolicy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.HOUR_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.DAY_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.KEEP_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.RECENT_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.KEEP_RECENT_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.MB` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.GB` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.RESERVE_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.CAP_CHOICES` | val | `List<Long>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.DEFAULT_CAP` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept` | data class | `class Kept(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept()` | constructor | `Kept(val id: String, val takenMs: Long, val lastAccessMs: Long, val bytes: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.takenMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.lastAccessMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Kept.bytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.capOrDefault` | fun | `fun capOrDefault(bytes: Long?): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.isRecent` | fun | `fun isRecent(takenMs: Long, nowMs: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.expiresAtMs` | fun | `fun expiresAtMs(k: Kept, nowMs: Long): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.isExpired` | fun | `fun isExpired(k: Kept, nowMs: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.capFor` | fun | `fun capFor(cap: Long, savedBytes: Long, freeBytes: Long): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.evictionOrder` | fun | `fun evictionOrder(nowMs: Long): Comparator<Kept>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.toEvict` | fun | `fun toEvict(kept: Collection<Kept>, open: Set<String>, cap: Long, nowMs: Long): List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit` | data class | `class Admit(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit()` | constructor | `Admit(val admitted: Boolean, val evict: List<String>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit.admitted` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.Admit.evict` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.admit` | fun | `fun admit(incoming: Long, kept: Collection<Kept>, open: Set<String>, cap: Long, nowMs: Long): Admit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.thumbOrder` | fun | `fun thumbOrder(nowMs: Long): Comparator<Kept>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CachePolicy.kt` | `CachePolicy.thumbsToEvict` | fun | `fun thumbsToEvict(kept: Collection<Kept>, goal: Long, nowMs: Long): List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject` | class | `class ChunkedObject internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.idHex` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.block` | val | `CloudEntry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.keptHead` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.objectLength` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.chunkCount` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkedObject.plainOf` | fun | `fun plainOf(index: Long): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks` | object | `object CloudChunks` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.CHUNK` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.HEAD` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.PHOTO_WINDOW` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.VIDEO_WINDOW` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.head` | fun | `fun head(reader: CloudReader, idHex: String, listedSize: Long, fetch: RangeFetch, store: SealedStore? = null): ChunkedObject` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.headAgain` | fun | `fun headAgain(reader: CloudReader, obj: ChunkedObject, fetch: RangeFetch, store: SealedStore?): ChunkedObject` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.window` | fun | `fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, sink: (index: Long, plain: ByteArray, length: Int) -> Unit)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.window` | fun | `fun window(reader: CloudReader, obj: ChunkedObject, first: Long, count: Int, fetch: RangeFetch, store: SealedStore?, sink: (index: Long, plain: ByteArray, le...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `CloudChunks.fromStore` | fun | `fun fromStore(reader: CloudReader, obj: ChunkedObject, index: Long, store: SealedStore, sink: (index: Long, plain: ByteArray, length: Int) -> Unit): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary` | interface | `interface CloudLibrary` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.state` | val | `StateFlow<LibraryState>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.read` | fun | `fun read(scope: CoroutineScope, allowMetered: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.details` | fun | `fun details(id: String): CloudEntry?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.olderCopies` | fun | `fun olderCopies(id: String): List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.phonePlace` | fun | `fun phonePlace(id: String): PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.thumbs` | val | `ThumbSource` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.originals` | val | `OriginalOpener` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `CloudLibrary.clearSaved` | fun | `fun clearSaved()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState` | sealed interface | `interface LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.rows` | val | `LibraryRows?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Idle` | data object | `object Idle : LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading` | data class | `class Reading(...) : LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading()` | constructor | `Reading(val done: Int, val total: Int, override val rows: LibraryRows?, val savedAtMs: Long = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading.done` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading.total` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Reading.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready` | data class | `class Ready(...) : LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready()` | constructor | `Ready(override val rows: LibraryRows, val health: LibraryHealth, val savedAtMs: Long, val fresh: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready.health` | val | `LibraryHealth` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Ready.fresh` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Offline` | data class | `class Offline(...) : LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Offline()` | constructor | `Offline(override val rows: LibraryRows?, val savedAtMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Offline.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk` | data class | `class NeedsMeteredOk(...) : LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk()` | constructor | `NeedsMeteredOk(val estimateBytes: Long, override val rows: LibraryRows?, val savedAtMs: Long = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk.estimateBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.NeedsMeteredOk.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused` | data class | `class Refused(...) : LibraryState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused()` | constructor | `Refused(val why: CloudWhy, override val rows: LibraryRows? = null, val savedAtMs: Long = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryState.Refused.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace` | sealed interface | `interface PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.Here` | data class | `class Here(...) : PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.Here()` | constructor | `Here(val folder: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.Here.folder` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.InTrash` | data object | `object InTrash : PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.NotFound` | data object | `object NotFound : PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `PhonePlace.NotChecked` | data object | `object NotChecked : PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth` | data class | `class LibraryHealth(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth()` | constructor | `LibraryHealth(val unreadable: Int = 0, val gaps: Int = 0, val badLines: Int = 0, val lost: Int = 0, val keyObjectMissing: Boolean = false)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.unreadable` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.gaps` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.badLines` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.lost` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.keyObjectMissing` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryHealth.complete` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows` | interface | `interface LibraryRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.size` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.entryCount` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.entryBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.id` | fun | `fun id(i: Int): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.takenMs` | fun | `fun takenMs(i: Int): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.sizeBytes` | fun | `fun sizeBytes(i: Int): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.mime` | fun | `fun mime(i: Int): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.isVideo` | fun | `fun isVideo(i: Int): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.width` | fun | `fun width(i: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.height` | fun | `fun height(i: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.isPrivate` | fun | `fun isPrivate(i: Int): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.hasThumb` | fun | `fun hasThumb(i: Int): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.onPhone` | fun | `fun onPhone(i: Int): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.lost` | fun | `fun lost(i: Int): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.olderCount` | fun | `fun olderCount(i: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.indexOf` | fun | `fun indexOf(id: String): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRows.EMPTY` | val | `LibraryRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow` | data class | `class LibraryRow(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow()` | constructor | `LibraryRow(val id: String, val takenMs: Long, val sizeBytes: Long, val mime: String, val width: Int = 0, val height: Int = 0, val isPrivate: Boolean = false,...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.takenMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.mime` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.width` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.height` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.isPrivate` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.hasThumb` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.onPhone` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.lost` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.olderCount` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `LibraryRow.isVideo` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ListRows` | class | `class ListRows(...) : LibraryRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ListRows()` | constructor | `ListRows(private val rows: List<LibraryRow>, entryCount: Int? = null, entryBytes: Long? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenWhy` | enum class | `class OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbSource` | interface | `interface ThumbSource` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbSource.jpeg` | fun | `fun jpeg(id: String, allowMetered: Boolean): ThumbResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbSource.onPhone` | fun | `fun onPhone(id: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult` | sealed interface | `interface ThumbResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Jpeg` | class | `class Jpeg(...) : ThumbResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Jpeg()` | constructor | `Jpeg(val bytes: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Jpeg.bytes` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.None` | data object | `object None : ThumbResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Damaged` | data object | `object Damaged : ThumbResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable` | data class | `class Unavailable(...) : ThumbResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable()` | constructor | `Unavailable(val why: OpenWhy, val refused: CloudWhy? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable.why` | val | `OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ThumbResult.Unavailable.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener` | interface | `interface OriginalOpener` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener.photo` | fun | `fun photo(id: String, allowMetered: Boolean, progress: (done: Long, total: Long) -> Unit): OpenResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener.video` | fun | `fun video(id: String, allowMetered: Boolean): VideoHandle` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OriginalOpener.onPhone` | fun | `fun onPhone(id: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult` | sealed interface | `interface OpenResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InMemory` | class | `class InMemory(...) : OpenResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InMemory()` | constructor | `InMemory(val bytes: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InMemory.bytes` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InCache` | class | `class InCache(...) : OpenResult, AutoCloseable` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InCache()` | constructor | `InCache(val file: File, private val release: () -> Unit)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.InCache.file` | val | `File` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed` | data class | `class Failed(...) : OpenResult` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed()` | constructor | `Failed(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed.why` | val | `OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `OpenResult.Failed.needBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `VideoHandle` | interface | `interface VideoHandle : AutoCloseable` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `VideoHandle.uri` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `VideoHandle.source` | val | `ChunkSource` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSource` | interface | `interface ChunkSource` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSource.open` | fun | `fun open(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSource.read` | fun | `fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException` | class | `class ChunkSourceException(...) : IOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException()` | constructor | `ChunkSourceException(val why: OpenWhy, val refused: CloudWhy? = null, val needBytes: Long = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException.why` | val | `OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `ChunkSourceException.needBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue` | interface | `interface RestoreQueue` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.state` | val | `StateFlow<RestoreState>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.check` | fun | `fun check(ids: List<String>): RestoreCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.start` | fun | `fun start(ids: List<String>, allowMetered: Boolean): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.stop` | fun | `fun stop()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.continueNow` | fun | `fun continueNow()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.retryFailed` | fun | `fun retryFailed()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.clearNow` | fun | `fun clearNow(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreQueue.networkNow` | fun | `fun networkNow(allowMetered: Boolean): RestoreNetwork?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreNetwork` | enum class | `class RestoreNetwork` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreStatus` | enum class | `class RestoreStatus` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreWhy` | enum class | `class RestoreWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState` | data class | `class RestoreState(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState()` | constructor | `RestoreState(val status: RestoreStatus = RestoreStatus.IDLE, val total: Int = 0, val restored: Int = 0, val alreadyHere: Int = 0, val inTrash: Int = 0, val f...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.status` | val | `RestoreStatus` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.total` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.restored` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.alreadyHere` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.inTrash` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.failed` | val | `Map<RestoreWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.failedIds` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.bytesTotal` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.bytesDone` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.needBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.allowMetered` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.datesNotKept` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.failedCount` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreState.left` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreRefusal` | enum class | `class RestoreRefusal` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck` | data class | `class RestoreCheck(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck()` | constructor | `RestoreCheck(val photos: Int, val videos: Int, val bytes: Long, val freeBytes: Long, val alreadyHere: Int = 0, val refusals: List<RestoreRefusal> = emptyList())` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.photos` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.videos` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.bytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.freeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.alreadyHere` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.refusals` | val | `List<RestoreRefusal>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.count` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudLibraryApi.kt` | `RestoreCheck.allowed` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `Link` | enum class | `class Link` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader` | class | `class CloudReader @SealedBucketInternal constructor(...) : AutoCloseable` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.stamp` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.targetId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.lostIds` | val | `Set<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.closed` | var | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.reads` | val | `BucketReads` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.newReads` | fun | `fun newReads(stop: () -> Boolean = { false }): BucketReads` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.link` | fun | `fun link(): Link` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.gate` | fun | `fun gate(allowMetered: Boolean): OpenWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck` | sealed interface | `interface RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Ok` | data class | `class Ok(...) : RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Ok()` | constructor | `Ok(val keyObjectMissing: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Ok.keyObjectMissing` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Refused` | data class | `class Refused(...) : RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Refused()` | constructor | `Refused(val why: CloudWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Refused.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Unreachable` | data object | `object Unreachable : RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.RepoCheck.Closed` | data object | `object Closed : RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.check` | fun | `fun check(): RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.closeWith` | fun | `fun closeWith(job: Job)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.INTERACTIVE_TRIES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MarksPending` | class | `class MarksPending(...) : LibraryRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MarksPending()` | constructor | `MarksPending(private val rows: LibraryRows)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit` | class | `class LibraryVisit @SealedBucketInternal constructor(...) : CloudLibrary, ShareMaker` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.meteredAllowed` | var | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.screenStarted` | fun | `fun screenStarted()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.screenStopped` | fun | `fun screenStopped()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.end` | fun | `fun end()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.RECHECK_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `ShareMaker` | interface | `interface ShareMaker` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `ShareMaker.entries` | fun | `fun entries(ids: List<String>): List<CloudEntry>?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `ShareMaker.make` | fun | `fun make(request: ShareRequest, service: ShareRegistrar?, failed: ShareRegistrationFailed?, progress: (Int, Int) -> Unit, stop: () -> Boolean): MadeLink` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink` | class | `class MadeLink(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink()` | constructor | `MadeLink(val created: ShareCreated, val listed: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink.created` | val | `ShareCreated` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `MadeLink.listed` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies` | data class | `class SavedCopies(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies()` | constructor | `SavedCopies(val items: Int, val bytes: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies.items` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SavedCopies.bytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found` | sealed interface | `interface Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here` | data class | `class Here(...) : Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here()` | constructor | `Here(val folder: String, val how: How, val newRow: BackupSource? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here.folder` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here.how` | val | `How` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.Here.newRow` | val | `BackupSource?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.InTrash` | data object | `object InTrash : Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.NotHere` | data object | `object NotHere : Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.NeedsDownload` | data object | `object NeedsDownload : Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `Found.CannotTell` | data object | `object CannotTell : Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow` | data class | `class PhoneRow(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow()` | constructor | `PhoneRow(val mediaId: Long, val relativePath: String, val name: String, val sizeBytes: Long, val modifiedMs: Long, val generation: Long, val takenMs: Long, v...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.mediaId` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.relativePath` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.name` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.generation` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.takenMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.trashed` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.video` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneRow.untyped` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `View` | enum class | `class View` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `NoLocationAccess` | class | `class NoLocationAccess(...) : IOException("...", cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `NoLocationAccess()` | constructor | `NoLocationAccess(cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide` | interface | `interface PhoneSide` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.seesEverything` | fun | `fun seesEverything(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.readsOriginals` | fun | `fun readsOriginals(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.library` | fun | `fun library(): List<BackupSource>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.sameSize` | fun | `fun sameSize(sizeBytes: Long): List<PhoneRow>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.row` | fun | `fun row(row: PhoneRow): PhoneRow?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.hash` | fun | `fun hash(row: PhoneRow, view: View): Fingerprint` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.freeBytes` | fun | `fun freeBytes(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.create` | fun | `fun create(entry: CloudEntry): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.look` | fun | `fun look(uri: String): RowState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.open` | fun | `fun open(uri: String): PendingFile?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.keepDate` | fun | `fun keepDate(uri: String, timeMs: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.publish` | fun | `fun publish(uri: String): PublishedRow` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.delete` | fun | `fun delete(uri: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneSide.sweepUntracked` | fun | `fun sweepUntracked(tracked: Set<String>, waiting: List<CloudEntry>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneFull` | class | `class PhoneFull(...) : IOException("...", cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PhoneFull()` | constructor | `PhoneFull(cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow` | data class | `class PublishedRow(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow()` | constructor | `PublishedRow(val mediaId: Long, val relativePath: String, val name: String, val sizeBytes: Long, val modifiedMs: Long, val key: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.mediaId` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.relativePath` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.name` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PublishedRow.key` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState` | sealed interface | `interface RowState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Gone` | data object | `object Gone : RowState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Pending` | data class | `class Pending(...) : RowState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Pending()` | constructor | `Pending(val length: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Pending.length` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Published` | data class | `class Published(...) : RowState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Published()` | constructor | `Published(val row: PublishedRow)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `RowState.Published.row` | val | `PublishedRow` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile` | interface | `interface PendingFile : Closeable` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.length` | fun | `fun length(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.cut` | fun | `fun cut(length: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.read` | fun | `fun read(): InputStream` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.write` | fun | `fun write(position: Long, bytes: ByteArray, offset: Int, length: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/PhoneSide.kt` | `PendingFile.sync` | fun | `fun sync()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader` | interface | `interface BucketReader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.check` | fun | `fun check(): CloudReader.RepoCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.gate` | fun | `fun gate(allowMetered: Boolean): OpenWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.head` | fun | `fun head(id: String, listedSize: Long): ChunkedObject` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `BucketReader.window` | fun | `fun window(obj: ChunkedObject, first: Long, count: Int, sink: (index: Long, plain: ByteArray, length: Int) -> Unit)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerSide` | interface | `interface LedgerSide` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerSide.records` | fun | `fun records(): Map<String, BackupRecord>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerSide.record` | fun | `fun record(record: BackupRecord)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerOf` | class | `class LedgerOf(...) : LedgerSide` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `LedgerOf()` | constructor | `LedgerOf(private val ledger: BackupLedger, private val targetId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreStop` | enum class | `class RestoreStop(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreStop.status` | val | `RestoreStatus` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine` | class | `class RestoreEngine(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine()` | constructor | `RestoreEngine(private val queue: RestoreQueueFile, private val bucket: BucketReader, private val phone: PhoneSide, private val ledger: LedgerSide, private va...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.run` | fun | `fun run(): RestoreState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.RESERVE_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.SYNC_EVERY` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `RestoreEngine.dateOf` | fun | `fun dateOf(entry: CloudEntry): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen` | data class | `class Chosen(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen()` | constructor | `Chosen(val id: String, val size: Long, val video: Boolean, val onPhone: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.video` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `Chosen.onPhone` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts` | data class | `class RestoreFacts(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts()` | constructor | `RestoreFacts(val seesEverything: Boolean, val readsOriginals: Boolean, val freeBytes: Long, val backupActive: Boolean, val restoreQueued: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.seesEverything` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.readsOriginals` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.freeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.backupActive` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.restoreQueued` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.chosen` | fun | `fun chosen(ids: List<String>, rows: LibraryRows?, details: suspend (String) -> CloudEntry?): List<Chosen>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreFacts.kt` | `RestoreFacts.check` | fun | `fun check(chosen: List<Chosen>, f: RestoreFacts): RestoreCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreSession` | class | `class RestoreSession internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreSession.stamp` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreSession.targetId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen` | sealed interface | `interface RestoreOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Ready` | class | `class Ready internal constructor(...) : RestoreOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Ready.session` | val | `RestoreSession` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Cannot` | class | `class Cannot(...) : RestoreOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Cannot()` | constructor | `Cannot(val why: CloudWhy?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreOpen.Cannot.why` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob` | class | `class RestoreJob internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.state` | fun | `fun state(): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.stop` | fun | `fun stop(): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.continueNow` | fun | `fun continueNow(): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.retryFailed` | fun | `fun retryFailed(): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.pause` | fun | `fun pause(status: RestoreStatus, refused: CloudWhy? = null): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.clear` | fun | `fun clear(phone: PhoneSide)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.open` | fun | `fun open(scope: CoroutineScope): RestoreOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.queueOf` | fun | `fun queueOf(session: RestoreSession): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.beginIn` | fun | `fun beginIn(session: RestoreSession, items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide): RestoreState?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.check` | fun | `fun check(chosen: List<Chosen>, backupActive: () -> Boolean, restoreWorkActive: () -> Boolean): RestoreCheck` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.runIn` | fun | `fun runIn(session: RestoreSession, stop: () -> RestoreStop?, onState: (RestoreState) -> Unit = {}): RestoreState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run` | sealed interface | `interface Run` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Ended` | class | `class Ended(...) : Run` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Ended()` | constructor | `Ended(val state: RestoreState)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Ended.state` | val | `RestoreState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Cannot` | class | `class Cannot(...) : Run` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Cannot()` | constructor | `Cannot(val why: CloudWhy?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.Cannot.why` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.Run.NoQueue` | data object | `object NoQueue : Run` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.begin` | fun | `fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean, phone: () -> PhoneSide): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreJob.kt` | `RestoreJob.run` | fun | `fun run(scope: CoroutineScope, stop: () -> RestoreStop?, onState: (RestoreState) -> Unit = {}): Run` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Step` | enum class | `class Step` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Step.ended` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem` | data class | `class QueuedItem(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem()` | constructor | `QueuedItem(val id: String, val size: Long, val step: Step = Step.WAITING, val uri: String? = null, val done: Long = 0, val why: RestoreWhy? = null, val dateL...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.step` | val | `Step` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.uri` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.done` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.why` | val | `RestoreWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.dateLost` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueuedItem.shown` | val | `Shown?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown` | data class | `class Shown(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown()` | constructor | `Shown(val mediaId: Long, val sizeBytes: Long, val modifiedMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.mediaId` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.same` | fun | `fun same(row: PublishedRow): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `Shown.of` | fun | `fun of(row: PublishedRow)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData` | data class | `class QueueData(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData()` | constructor | `QueueData(val status: RestoreStatus, val items: List<QueuedItem>, val allowMetered: Boolean = false, val refused: CloudWhy? = null, val needBytes: Long = 0, ...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.status` | val | `RestoreStatus` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.items` | val | `List<QueuedItem>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.allowMetered` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.needBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.orphans` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `QueueData.state` | fun | `fun state(): RestoreState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile` | class | `class RestoreQueueFile(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile()` | constructor | `RestoreQueueFile(private val file: File, private val stamp: String?, private val writer: (File, ByteArray) -> Unit = ::writeSynced)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.load` | fun | `fun load(): QueueData?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.save` | fun | `fun save(data: QueueData): Unit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.begin` | fun | `fun begin(items: List<Pair<String, Long>>, allowMetered: Boolean): QueueData?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.stop` | fun | `fun stop(): QueueData?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.continueNow` | fun | `fun continueNow(): QueueData?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.retryFailed` | fun | `fun retryFailed(): QueueData?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.pause` | fun | `fun pause(status: RestoreStatus, refused: CloudWhy? = null): QueueData?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.delete` | fun | `fun delete(): Unit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.uris` | fun | `fun uris(): List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.VERSION` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.FILE_NAME` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreQueue.kt` | `RestoreQueueFile.writeSynced` | fun | `fun writeSynced(file: File, bytes: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceWhy` | enum class | `class ServiceWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceFailed` | class | `class ServiceFailed(...) : IOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceFailed()` | constructor | `ServiceFailed(val why: ServiceWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceFailed.why` | val | `ServiceWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar` | class | `class ServiceRegistrar @SealedBucketInternal constructor(...) : ShareRegistrar` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.stop` | fun | `fun stop()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.ping` | fun | `fun ping()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.failure` | fun | `fun failure(code: Int): ServiceWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar.reasonOf` | fun | `fun reasonOf(e: NetError): ServiceWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest` | class | `class ShareRequest(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest()` | constructor | `ShareRequest(val items: List<CloudEntry>, val expiry: ShareExpiry, val tier: ShareTier, val viewer: String, val title: String? = null, val allowMetered: Bool...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.items` | val | `List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.expiry` | val | `ShareExpiry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.tier` | val | `ShareTier` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.viewer` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.title` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRequest.allowMetered` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed` | class | `class ShareFailed(...) : IOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed()` | constructor | `ShareFailed(val why: OpenWhy, val refused: CloudWhy? = null, val missing: List<String> = emptyList(), val damaged: List<String> = emptyList())` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.why` | val | `OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.missing` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareFailed.damaged` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRegistrationFailed` | class | `class ShareRegistrationFailed internal constructor(...) : IOException("...", cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareRegistrationFailed.id` | val | `ShareId` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated` | class | `class ShareCreated(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated()` | constructor | `ShareCreated(val link: ShareLink, val record: ShareRecord, val endMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated.link` | val | `ShareLink` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated.record` | val | `ShareRecord` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreated.endMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry` | sealed interface | `interface ShareExpiry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.durationMs` | val | `Long?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.allows` | fun | `fun allows(tier: ShareTier): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.endMs` | fun | `fun endMs(nowMs: Long): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.Fixed` | enum class | `class Fixed(...) : ShareExpiry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.Custom` | data class | `class Custom internal constructor(...) : ShareExpiry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.Custom.minutes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.DEFAULT` | val | `ShareExpiry` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.choices` | fun | `fun choices(tier: ShareTier): List<Fixed>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.minMinutes` | fun | `fun minMinutes(tier: ShareTier): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.maxMinutes` | fun | `fun maxMinutes(tier: ShareTier): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareExpiry.kt` | `ShareExpiry.custom` | fun | `fun custom(minutes: Long, tier: ShareTier): Custom?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId` | class | `class ShareId private constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.hex` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.objectName` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.PREFIX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.random` | fun | `fun random(rng: (Int) -> ByteArray): ShareId` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareId.kt` | `ShareId.parse` | fun | `fun parse(hex: String): ShareId?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink` | class | `class ShareLink private constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.viewer` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.tier` | val | `ShareTier` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.id` | val | `ShareId` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.manifestUrl` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.text` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.s` | fun | `fun s(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.presigned` | fun | `fun presigned(viewer: String, s: ByteArray, id: ShareId, manifestUrl: String): ShareLink` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.service` | fun | `fun service(viewer: String, s: ByteArray, id: ShareId): ShareLink` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareLink.kt` | `ShareLink.parse` | fun | `fun parse(text: String): ShareLink?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList` | class | `class ShareList @SealedBucketInternal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.unreadable` | fun | `fun unreadable(): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.all` | fun | `fun all(): List<ShareRecord>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.liveCount` | fun | `fun liveCount(nowMs: Long): Int?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.startOver` | fun | `fun startOver()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.markCancelled` | fun | `fun markCancelled(id: ShareId): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.remove` | fun | `fun remove(id: ShareId): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.FILE` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest` | class | `class ShareManifest(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest()` | constructor | `ShareManifest(val createdMs: Long, val endMs: Long, val title: String?, val items: List<Item>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.createdMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.endMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.title` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.items` | val | `List<Item>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item` | class | `class Item(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item()` | constructor | `Item(val id: String, val name: String, val mime: String, val size: Long, val width: Int, val height: Int, val takenMs: Long, val original: ByteArray, val thu...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.id` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.name` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.mime` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.width` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.height` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.takenMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.original` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.thumb` | val | `ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Item.urls` | val | `Urls?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls` | class | `class Urls(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls()` | constructor | `Urls(val original: String, val thumb: String?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls.original` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Urls.thumb` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.wipe` | fun | `fun wipe()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.toBytes` | fun | `fun toBytes(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read` | sealed interface | `interface Read` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Ok` | class | `class Ok(...) : Read` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Ok()` | constructor | `Ok(val manifest: ShareManifest)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Ok.manifest` | val | `ShareManifest` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Newer` | data object | `object Newer : Read` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.Read.Damaged` | data object | `object Damaged : Read` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.VERSION` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.MAX_ITEMS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.MAX_TITLE` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.TOP_KEYS` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.ITEM_KEYS` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.URL_KEYS` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareManifest.kt` | `ShareManifest.read` | fun | `fun read(plain: ByteArray, tier: ShareTier): Read` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareState` | enum class | `class ShareState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord` | class | `class ShareRecord(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord()` | constructor | `ShareRecord(val id: ShareId, s: ByteArray, val tier: ShareTier, val createdMs: Long, val endMs: Long, val photos: Int, val videos: Int, val link: String, val...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.id` | val | `ShareId` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.tier` | val | `ShareTier` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.createdMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.endMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.photos` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.videos` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.link` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.serviceHost` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.cancelled` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.s` | fun | `fun s(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRecord.kt` | `ShareRecord.state` | fun | `fun state(nowMs: Long): ShareState` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar` | interface | `interface ShareRegistrar` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.register` | fun | `fun register(id: ShareId, expMs: Long, keys: List<String>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.cancel` | fun | `fun cancel(id: ShareId)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.cancelAll` | fun | `fun cancelAll()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareRegistrar.kt` | `ShareRegistrar.MAX_KEYS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite` | class | `class ShareSite(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite()` | constructor | `ShareSite(val viewer: String, token: String?, val consentHost: String, val targetId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.viewer` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.consentHost` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.targetId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.hasToken` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.consents` | fun | `fun consents(host: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.serviceReady` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.tokenText` | fun | `fun tokenText(): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.withViewer` | fun | `fun withViewer(origin: String): ShareSite` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.withToken` | fun | `fun withToken(text: String?): ShareSite` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.withConsent` | fun | `fun withConsent(on: Boolean): ShareSite` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSite.wipe` | fun | `fun wipe()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore` | class | `class ShareSiteStore(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore()` | constructor | `ShareSiteStore(private val file: File, private val deviceKey: SecretWrap)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.load` | fun | `fun load(targetId: String): ShareSite?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.save` | fun | `fun save(site: ShareSite)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareSite.kt` | `ShareSiteStore.FILE` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareTier.kt` | `ShareTier` | enum class | `class ShareTier(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareTier.kt` | `ShareTier.number` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareTier.kt` | `ShareTier.of` | fun | `fun of(number: Int): ShareTier?` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement` | enum class | `class BackupArrangement(...)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement.label` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement.example` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupArrangement.of` | fun | `fun of(name: String?): BackupArrangement` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource` | data class | `class BackupSource(...)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource()` | constructor | `BackupSource(val key: String, val name: String, val relativePath: String, val sizeBytes: Long, val modifiedMs: Long, val dateMs: Long, val mediaId: Long, val...` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.key` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.name` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.relativePath` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.dateMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.mediaId` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.mime` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.untyped` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.width` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupSource.height` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout` | object | `object BackupLayout` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.MAX_NAME` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.FOLDER` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.NOMEDIA` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.TEMP_SUFFIX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.folders` | fun | `fun folders(arrangement: BackupArrangement, source: BackupSource, zone: ZoneId = ZoneId.systemDefault()): List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.safeSegment` | fun | `fun safeSegment(raw: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.fileName` | fun | `fun fileName(raw: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.freeName` | fun | `fun freeName(name: String, taken: (String) -> Boolean): String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.numbered` | fun | `fun numbered(name: String, n: Int): String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.tempName` | fun | `fun tempName(name: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.isTemp` | fun | `fun isTemp(name: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupLayout.kt` | `BackupLayout.path` | fun | `fun path(folders: List<String>, name: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord` | data class | `class BackupRecord(...)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord()` | constructor | `BackupRecord(val key: String, val sizeBytes: Long, val modifiedMs: Long, val destPath: String, val atMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.key` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.destPath` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRecord.atMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip` | data class | `class BackupSkip(...)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip()` | constructor | `BackupSkip(val key: String, val sizeBytes: Long, val modifiedMs: Long, val reason: String, val atMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.key` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.sizeBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.modifiedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.reason` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.atMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSkip.TOO_BIG` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun` | data class | `class BackupRun(...)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun()` | constructor | `BackupRun(val finishedMs: Long, val copied: Int, val bytes: Long, val failed: Int, val complete: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.finishedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.copied` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.bytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.failed` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupRun.complete` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan` | data class | `class BackupPlan(...)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan()` | constructor | `BackupPlan(val pending: List<BackupSource>, val done: Int, val skipped: Int = 0, val missing: Int = 0)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.pending` | val | `List<BackupSource>` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.done` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.skipped` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.missing` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlan.pendingBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlanner` | object | `object BackupPlanner` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupPlanner.plan` | fun | `fun plan(sources: List<BackupSource>, ledger: Map<String, BackupRecord>, skipped: Map<String, BackupSkip> = emptyMap(), isOnDrive: (BackupRecord) -> Boolean ...` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace` | sealed interface | `interface BackupSpace` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Ok` | data object | `object Ok : BackupSpace` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused` | data class | `class Refused(...) : BackupSpace` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused()` | constructor | `Refused(val needed: Long, val free: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused.needed` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.Refused.free` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.RESERVE_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/domain/BackupPlan.kt` | `BackupSpace.check` | fun | `fun check(needed: Long, free: Long?): BackupSpace` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor` | interface | `interface BucketDoor` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.bucket` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.send` | fun | `fun send(call: BucketCall): HttpResponse` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.nowMs` | fun | `fun nowMs(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.adjustClock` | fun | `fun adjustClock(serverMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketDoor.cancel` | fun | `fun cancel()` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketConsent` | fun interface | `interface BucketConsent` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketConsent.allows` | fun | `fun allows(host: String, bucket: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall` | class | `class BucketCall(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall()` | constructor | `BucketCall(val method: String, val key: String?, val query: List<Pair<String, String>> = emptyList(), val headers: Map<String, String> = emptyMap(), val body...` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.method` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.key` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.query` | val | `List<Pair<String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.headers` | val | `Map<String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.body` | val | `BucketBody?` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketDoor.kt` | `BucketCall.payloadSha256` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint` | object | `object BucketEndpoint` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host` | sealed interface | `interface Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Ok` | data class | `class Ok(...) : Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Ok()` | constructor | `Ok(val host: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Ok.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.Empty` | data object | `object Empty : Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.NotHttps` | data object | `object NotHttps : Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.HasPortPathOrUser` | data object | `object HasPortPathOrUser : Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.NotAName` | data object | `object NotAName : Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.Host.AnAddress` | data object | `object AnAddress : Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.host` | fun | `fun host(text: String): Host` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.bucket` | fun | `fun bucket(text: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.prefix` | fun | `fun prefix(text: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketEndpoint.kt` | `BucketEndpoint.region` | fun | `fun region(text: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody` | class | `class BucketBody(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody()` | constructor | `BucketBody(val length: Long, val writeTo: (OutputStream) -> Unit)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody.length` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketBody.writeTo` | val | `(OutputStream) -> Unit` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest` | class | `class BucketRequest(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest()` | constructor | `BucketRequest(val method: String, val url: String, val headers: Map<String, String>, val body: BucketBody? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.method` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.url` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.headers` | val | `Map<String` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketRequest.body` | val | `BucketBody?` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketTransport` | interface | `interface BucketTransport` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketTransport.send` | fun | `fun send(request: BucketRequest): HttpResponse` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `BucketTransport.cancelAll` | fun | `fun cancelAll()` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `RequestStopped` | class | `class RequestStopped : InterruptedIOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/BucketTransport.kt` | `RequestStopped()` | constructor | `RequestStopped()` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse` | class | `class HttpResponse(...) : Closeable` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse()` | constructor | `HttpResponse(val code: Int, private val headers: Map<String, String>, val body: InputStream?, val errorBody: ByteArray = ByteArray(0), private val onClose: (...` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.code` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.body` | val | `InputStream?` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.errorBody` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.finalUrl` | var | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.header` | fun | `fun header(name: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpResponse.hasHeaderStartingWith` | fun | `fun hasHeaderStartingWith(prefix: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpTransport` | interface | `interface HttpTransport` |
| `cloudcore/com/markfoundry/sealedbucket/net/HttpTransport.kt` | `HttpTransport.get` | fun | `fun get(url: String, headers: Map<String, String>): HttpResponse` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError` | sealed class | `class NetError(...) : IOException(message, cause)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.ConsentRequired` | class | `class ConsentRequired(...) : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.ConsentRequired()` | constructor | `ConsentRequired(val modelId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.ConsentRequired.modelId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadUrl` | class | `class BadUrl : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadUrl()` | constructor | `BadUrl()` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.InsecureUrl` | class | `class InsecureUrl(...) : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.InsecureUrl()` | constructor | `InsecureUrl(val scheme: String?)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.InsecureUrl.scheme` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HostNotAllowed` | class | `class HostNotAllowed(...) : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HostNotAllowed()` | constructor | `HostNotAllowed(val host: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HostNotAllowed.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.TooManyRedirects` | class | `class TooManyRedirects : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.TooManyRedirects()` | constructor | `TooManyRedirects()` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HttpStatus` | class | `class HttpStatus(...) : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HttpStatus()` | constructor | `HttpStatus(val code: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.HttpStatus.code` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadRequestHeader` | class | `class BadRequestHeader(...) : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadRequestHeader()` | constructor | `BadRequestHeader(val header: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadRequestHeader.header` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadAnswer` | class | `class BadAnswer(...) : NetError("...")` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadAnswer()` | constructor | `BadAnswer(val what: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.BadAnswer.what` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.Unreachable` | class | `class Unreachable(...) : NetError("...", cause)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.Unreachable()` | constructor | `Unreachable(cause: Throwable)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.CertificateDates` | class | `class CertificateDates(...) : NetError("...", cause)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.CertificateDates()` | constructor | `CertificateDates(cause: Throwable)` |
| `cloudcore/com/markfoundry/sealedbucket/net/NetError.kt` | `NetError.retryable` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress` | object | `object ShareAddress` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.viewer` | fun | `fun viewer(typed: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.host` | fun | `fun host(origin: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.link` | fun | `fun link(origin: String, fragment: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.splitLink` | fun | `fun splitLink(text: String): Pair<String, String>?` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareAddress.kt` | `ShareAddress.isObjectUrl` | fun | `fun isObjectUrl(url: String, name: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor` | interface | `interface ShareDoor` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.send` | fun | `fun send(method: String, path: String, body: ByteArray? = null): ShareAnswer` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.cancel` | fun | `fun cancel()` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareDoor.TOKEN` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareConsent` | fun interface | `interface ShareConsent` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareConsent.allows` | fun | `fun allows(host: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer` | class | `class ShareAnswer(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer()` | constructor | `ShareAnswer(val code: Int, val body: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer.code` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/net/ShareDoor.kt` | `ShareAnswer.body` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials` | class | `class BucketCredentials(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials()` | constructor | `BucketCredentials(val keyId: String, val secret: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials.keyId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `BucketCredentials.secret` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4` | object | `object SigV4` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed` | class | `class Signed(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed()` | constructor | `Signed(val headers: Map<String, String>, val signedHeaders: String, val signature: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed.headers` | val | `Map<String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed.signedHeaders` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Signed.signature` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.sign` | fun | `fun sign(credentials: BucketCredentials, region: String, method: String, path: String, query: List<Pair<String, String>>, headers: Map<String, String>, paylo...` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned` | class | `class Presigned(...)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned()` | constructor | `Presigned(val url: String, val signature: String)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned.url` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.Presigned.signature` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.MAX_EXPIRES_S` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.presign` | fun | `fun presign(credentials: BucketCredentials, region: String, host: String, bucket: String, key: String, amzDate: String, expiresSeconds: Long): Presigned` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.UNSIGNED_PAYLOAD` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.encodePath` | fun | `fun encodePath(path: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.encodeQueryPart` | fun | `fun encodeQueryPart(s: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.canonicalQuery` | fun | `fun canonicalQuery(query: List<Pair<String, String>>): String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.sha256Hex` | fun | `fun sha256Hex(bytes: ByteArray, off: Int = 0, len: Int = bytes.size): String` |
| `cloudcore/com/markfoundry/sealedbucket/net/SigV4.kt` | `SigV4.EMPTY_SHA256` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode` | class | `class RecoveryCode private constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.text` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.groups` | val | `List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.lastFour` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.matchesLastFour` | fun | `fun matchesLastFour(input: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.forSpeech` | fun | `fun forSpeech(): List<String>` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.deriveKey` | fun | `fun deriveKey(salt: ByteArray, info: ByteArray, length: Int): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed` | sealed interface | `interface Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.Ok` | data class | `class Ok(...) : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.Ok()` | constructor | `Ok(val code: RecoveryCode)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.Ok.code` | val | `RecoveryCode` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.WrongLength` | data class | `class WrongLength(...) : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.WrongLength()` | constructor | `WrongLength(val characters: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.WrongLength.characters` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadCharacter` | data class | `class BadCharacter(...) : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadCharacter()` | constructor | `BadCharacter(val char: Char)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadCharacter.char` | val | `Char` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.Parsed.BadChecksum` | data object | `object BadChecksum : Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.SECRET_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.CHECK_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.LENGTH` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.GROUP_SIZE` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.ALPHABET` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.generate` | fun | `fun generate(random: SecureRandom = Rng.secure): RecoveryCode` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.parse` | fun | `fun parse(input: String): Parsed` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.normalize` | fun | `fun normalize(input: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/vault/RecoveryCode.kt` | `RecoveryCode.formatPartial` | fun | `fun formatPartial(input: String): String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway` | class | `class BucketGateway(...) : BucketDoor` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway()` | constructor | `BucketGateway(private val policy: BucketPolicy, private val transport: BucketTransport, private val consent: BucketConsent, private val credentials: () -> Bu...` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway.USER_AGENT` | const val | `(inferred)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketGateway.kt` | `BucketGateway.allowed` | fun | `fun allowed(name: String): Boolean` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy` | class | `class BucketPolicy private constructor(...)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.host` | val | `String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.bucket` | val | `String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.hostHeader` | val | `String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.scheme` | val | `String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.check` | fun | `fun check(url: String): URI` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/BucketPolicy.kt` | `BucketPolicy.forDestination` | fun | `fun forDestination(host: String, bucket: String): BucketPolicy?` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/JdkTransport.kt` | `JdkTransport` | class | `class JdkTransport @TestOnlyNetworkHook internal constructor(...) : HttpTransport, BucketTransport` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/JdkTransport.kt` | `JdkTransport()` | constructor | `JdkTransport()` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway` | class | `class ShareGateway(...) : ShareDoor` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway()` | constructor | `ShareGateway(private val policy: SharePolicy, private val transport: BucketTransport, private val consent: ShareConsent, private val token: () -> String?, pr...` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.DEADLINE_MS` | const val | `(inferred)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.OWNER_HEADER` | const val | `(inferred)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.MAX_ANSWER` | const val | `(inferred)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.MAX_BODY` | const val | `(inferred)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/ShareGateway.kt` | `ShareGateway.allowed` | fun | `fun allowed(method: String, path: String, body: ByteArray?): Boolean` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy` | class | `class SharePolicy private constructor(...)` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.host` | val | `String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.hostHeader` | val | `String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.url` | fun | `fun url(path: String): String` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.check` | fun | `fun check(url: String): URI` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/SharePolicy.kt` | `SharePolicy.forSite` | fun | `fun forSite(host: String): SharePolicy?` |
| `cloudcore-jdk/com/markfoundry/sealedbucket/net/TestOnlyNetworkHook.kt` | `TestOnlyNetworkHook` | annotation class | `class TestOnlyNetworkHook` |

## Held back (`@SealedBucketInternal`)

| file | declaration | kind | signature, or a property's type |
|---|---|---|---|
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination` | class | `class CloudDestination(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination()` | constructor | `CloudDestination(val host: String, val bucket: String, val prefix: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination.bucket` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `CloudDestination.prefix` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget` | class | `class BucketBackupTarget(...) : KeyedTarget` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget()` | constructor | `BucketBackupTarget(private val s3: S3Client, private val keys: CloudKeys, private val code: CloudCode, private val index: CloudIndex, private val state: Clou...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays` | data class | `class Strays(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays()` | constructor | `Strays(val segments: Int, val objects: Int, val thumbnails: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays.segments` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays.objects` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.Strays.thumbnails` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.MIN_PART` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.DEFAULT_UPLOADS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.MAX_PARTS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.MAX_PART` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.RECONCILE_EVERY_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/BucketBackupTarget.kt` | `BucketBackupTarget.partSize` | fun | `fun partSize(objectLength: Long): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCode.kt` | `CloudCode.generate` | fun | `fun generate(): CloudCode` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `Gcm` | object | `object Gcm` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `Gcm.seal` | fun | `fun seal(key: ByteArray, plain: ByteArray, ad: ByteArray, random: SecureRandom = Rng.secure): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `Gcm.open` | fun | `fun open(key: ByteArray, sealed: ByteArray, ad: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudCrypto.kt` | `hkdfSha256` | fun | `fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo` | object | `object CloudRepo` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.newMaster` | fun | `fun newMaster(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.usable` | fun | `fun usable(master: ByteArray): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.check` | fun | `fun check(code: CloudCode): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.repoJson` | fun | `fun repoJson(code: CloudCode): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo` | data class | `class Repo(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo()` | constructor | `Repo(val version: Int, val check: String?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.version` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.check` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.Repo.isFor` | fun | `fun isFor(code: CloudCode): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.parseRepo` | fun | `fun parseRepo(bytes: ByteArray): Repo?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.markerVersion` | fun | `fun markerVersion(bytes: ByteArray): Int?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.isNewer` | fun | `fun isNewer(bytes: ByteArray): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.wrapMaster` | fun | `fun wrapMaster(code: CloudCode, master: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudEntry.kt` | `CloudRepo.unwrapMaster` | fun | `fun unwrapMaster(code: CloudCode, keyObject: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFailure` | interface | `interface CloudFailure` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFailure.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudUnavailable` | class | `class CloudUnavailable(...) : TargetUnavailable("...", cause), CloudFailure` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudUnavailable()` | constructor | `CloudUnavailable(override val why: CloudWhy, cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFull` | class | `class CloudFull(...) : TargetFull("...", cause), CloudFailure` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudFull()` | constructor | `CloudFull(cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudErrors` | object | `object CloudErrors` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudErrors.classify` | fun | `fun classify(e: IOException): IOException` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFailures.kt` | `CloudErrors.isTransient` | fun | `fun isTransient(e: IOException): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudCryptoException` | class | `class CloudCryptoException(...) : GeneralSecurityException(message, cause)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudCryptoException()` | constructor | `CloudCryptoException(message: String, cause: Throwable? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudFormat.openMeta` | fun | `fun openMeta(ikm: ByteArray, id: ByteArray, headerAndMeta: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream` | class | `class SealingOutputStream private constructor(...) : OutputStream()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream.plainBytes` | var | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream.finishStream` | fun | `fun finishStream()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `SealingOutputStream.fresh` | fun | `fun fresh(out: OutputStream, ikm: ByteArray, kind: Int, id: ByteArray, metaJson: ByteArray?, expected: Long?): SealingOutputStream` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys` | class | `class CloudKeys(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys()` | constructor | `CloudKeys(master: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.id` | fun | `fun id(sourceKey: String, size: Long, modifiedMs: Long): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.tag` | fun | `fun tag(id: ByteArray, size: Long, modifiedMs: Long): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.stamp` | fun | `fun stamp(targetId: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.objectKey` | fun | `fun objectKey(kind: Int, id: ByteArray, salt: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.openChunk` | fun | `fun openChunk(kind: Int, id: ByteArray, header: ByteArray, plain: Long, index: Long, sealed: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.master` | fun | `fun master(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.journal` | fun | `fun journal(): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.wipe` | fun | `fun wipe()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.hex` | fun | `fun hex(bytes: ByteArray): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudKeys.fromHex` | fun | `fun fromHex(text: String): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudSeal` | object | `object CloudSeal` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudSeal.seal` | fun | `fun seal(ikm: ByteArray, kind: Int, id: ByteArray, plain: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `CloudSeal.open` | fun | `fun open(ikm: ByteArray, kind: Int, id: ByteArray, bytes: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer` | class | `class RangedAnswer(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer()` | constructor | `RangedAnswer(val status: Int, val contentRange: String?, val bytes: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.status` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.contentRange` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `RangedAnswer.bytes` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `contentRangeIs` | fun | `fun contentRangeIs(header: String?, from: Long, to: Long, total: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudFormat.kt` | `contentRangeStarts` | fun | `fun contentRangeStarts(header: String?, count: Int, total: Long? = null): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead` | class | `class IndexRead(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead()` | constructor | `IndexRead(val entries: List<CloudEntry>, val segments: Int, val unreadable: Int, val gaps: List<Int>, val maxSeq: Int, val duplicateSeqs: Int = 0, val strays...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.entries` | val | `List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.segments` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.unreadable` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.gaps` | val | `List<Int>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.maxSeq` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.duplicateSeqs` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.strays` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `IndexRead.badLines` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex` | class | `class CloudIndex(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex()` | constructor | `CloudIndex(private val s3: S3Client, private val keys: CloudKeys, private val journal: File?, private val state: CloudState = CloudState(null), private val r...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.pendingCount` | fun | `fun pendingCount(): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.add` | fun | `fun add(entry: CloudEntry)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.flush` | fun | `fun flush()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.read` | fun | `fun read(): IndexRead` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.readAll` | fun | `fun readAll(): List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.seed` | fun | `fun seed(ids: Collection<String>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.ensureIndexed` | fun | `fun ensureIndexed(entry: CloudEntry)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.segmentId` | fun | `fun segmentId(name: ByteArray): ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.segmentId` | fun | `fun segmentId(nameHex: String): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.SEGMENT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudIndex.kt` | `CloudIndex.FLUSH_EVERY` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.probe` | fun | `fun probe(s3: S3Client): Probe` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.create` | fun | `fun create(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.writeMarker` | fun | `fun writeMarker(s3: S3Client, code: CloudCode, master: ByteArray, live: () -> Boolean = { true }): Created` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/CloudSetup.kt` | `CloudSetup.open` | fun | `fun open(s3: S3Client, code: CloudCode): Opened` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds` | class | `class ContentIds private constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.size` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.holders` | fun | `fun holders(sha256: String): List<Pair<String, Long>>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder` | class | `class Builder` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder()` | constructor | `Builder()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder.add` | fun | `fun add(sha256: String, id: String, size: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentIds.kt` | `ContentIds.Builder.build` | fun | `fun build(): ContentIds` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `ContentSource` | interface | `interface ContentSource : AutoCloseable` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/ContentSource.kt` | `ContentSource.read` | fun | `fun read(): ContentIds?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader` | sealed interface | `interface Reader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready` | class | `class Ready(...) : Reader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready()` | constructor | `Ready(val reader: CloudReader, val share: ShareTools)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready.reader` | val | `CloudReader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Ready.share` | val | `ShareTools` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Cannot` | class | `class Cannot(...) : Reader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.Reader.Cannot.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.reader` | fun | `fun reader(scope: CoroutineScope, link: () -> Link): Reader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Repository.kt` | `Repository.libraryParts` | fun | `fun libraryParts(parts: LibraryHost): LibraryParts` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error` | class | `class S3Error(...) : IOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error()` | constructor | `S3Error(val status: Int, val code: String?, val detail: String = "", val serverDateMs: Long? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.status` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.code` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.detail` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.serverDateMs` | val | `Long?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Error.retryable` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object` | class | `class S3Object(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object()` | constructor | `S3Object(val key: String, val size: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object.key` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Object.size` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head` | class | `class S3Head(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head()` | constructor | `S3Head(val length: Long, val tag: String?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.length` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Head.tag` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload` | class | `class S3Upload(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload()` | constructor | `S3Upload(val key: String, val uploadId: String, val initiatedMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload.key` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload.uploadId` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Upload.initiatedMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client` | class | `class S3Client(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client()` | constructor | `S3Client(private val gateway: BucketDoor, val prefix: String, private val stop: () -> Boolean = { false }, private val sleep: (Long) -> Unit = { Thread.sleep...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.prefix` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.halt` | fun | `fun halt(on: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.cancel` | fun | `fun cancel()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.failedInARow` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page` | class | `class Page(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page()` | constructor | `Page(val objects: List<S3Object>, val next: String?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page.objects` | val | `List<S3Object>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.Page.next` | val | `String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.list` | fun | `fun list(name: String, maxKeys: Int = 1000, token: String? = null): Page` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.listAll` | fun | `fun listAll(name: String): List<S3Object>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.listUploads` | fun | `fun listUploads(name: String): List<S3Upload>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.head` | fun | `fun head(name: String): S3Head?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.get` | fun | `fun get(name: String, range: LongRange? = null, limit: Int = MAX_OBJECT): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.getKeyObject` | fun | `fun getKeyObject(): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.getMarker` | fun | `fun getMarker(): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.put` | fun | `fun put(name: String, bytes: ByteArray, len: Int = bytes.size, meta: Map<String, String> = emptyMap(), sha256: String = SigV4.sha256Hex(bytes, 0, len))` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.etagsComparable` | var | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.firstBytes` | fun | `fun firstBytes(name: String, count: Int, total: Long? = null): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.getRanged` | fun | `fun getRanged(name: String, from: Long, toInclusive: Long): RangedAnswer` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.delete` | fun | `fun delete(name: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.createUpload` | fun | `fun createUpload(name: String, meta: Map<String, String>): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.uploadPart` | fun | `fun uploadPart(name: String, uploadId: String, number: Int, bytes: ByteArray, len: Int, sha256: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.complete` | fun | `fun complete(name: String, uploadId: String, parts: List<Pair<Int, String>>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.abort` | fun | `fun abort(name: String, uploadId: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.OCTETS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.TAG_HEADER` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.REPO_FILE_LIMIT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.tag` | fun | `fun tag(xml: String, name: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/S3Client.kt` | `S3Client.unescape` | fun | `fun unescape(s: String): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/StrictJson.kt` | `StrictJson` | object | `object StrictJson` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/StrictJson.kt` | `StrictJson.MAX_DEPTH` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/StrictJson.kt` | `StrictJson.isValid` | fun | `fun isValid(text: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Utf8.kt` | `Utf8` | object | `object Utf8` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/Utf8.kt` | `Utf8.strict` | fun | `fun strict(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache` | object | `object ChunkCache` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.DIR` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.RESERVE_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.newFolder` | fun | `fun newFolder(root: File): File` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.sweepOnce` | fun | `fun sweepOnce(root: File)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ChunkCache.kt` | `ChunkCache.sweep` | fun | `fun sweep(root: File)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `RangeFetch` | fun interface | `interface RangeFetch` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `RangeFetch.fetch` | fun | `fun fetch(from: Long, toInclusive: Long): RangedAnswer` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused` | open class | `class ChunkRefused(...) : IOException(message)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused()` | constructor | `ChunkRefused(val why: OpenWhy, message: String, val refused: CloudWhy? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused.why` | val | `OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudChunks.kt` | `ChunkRefused.refused` | val | `CloudWhy?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals` | class | `class CloudOriginals(...) : OriginalOpener` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals()` | constructor | `CloudOriginals(private val reader: CloudReader, private val openRoot: File, private val sizeOf: (String) -> Long?, private val freeBytes: () -> Long, private...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.IN_MEMORY_MAX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.SCHEME` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudOriginals.kt` | `CloudOriginals.MEMORY_CHUNKS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads` | class | `class BucketReads internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.list` | fun | `fun list(name: String, maxKeys: Int = 1000, token: String? = null): S3Client.Page` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.listAll` | fun | `fun listAll(name: String): List<S3Object>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.get` | fun | `fun get(name: String, limit: Int): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.getRanged` | fun | `fun getRanged(name: String, from: Long, toInclusive: Long): RangedAnswer` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `BucketReads.cancel` | fun | `fun cancel()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader()` | constructor | `CloudReader(private val makeClient: (stop: () -> Boolean, maxTries: Int) -> S3Client, private val keys: CloudKeys, private val code: CloudCode, val stamp: St...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.withKeys` | fun | `fun <T> withKeys(block: (CloudKeys) -> T): T` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/CloudReader.kt` | `CloudReader.withMaster` | fun | `fun <T> withMaster(block: (ByteArray) -> T): T` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats` | class | `class IndexStats(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats()` | constructor | `IndexStats(val segments: Int, val unreadable: Int, val gaps: Int, val maxSeq: Int, val duplicateSeqs: Int, val strays: Int, val badLines: Int)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.segments` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.unreadable` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.gaps` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.maxSeq` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.duplicateSeqs` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.strays` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/IndexMerge.kt` | `IndexStats.badLines` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryContents.kt` | `LibraryContents` | class | `class LibraryContents(...) : ContentSource` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryContents.kt` | `LibraryContents()` | constructor | `LibraryContents(private val reader: CloudReader, private val index: LibraryIndex, private val log: CoreLog = CoreLog.None)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex` | class | `class LibraryIndex(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex()` | constructor | `LibraryIndex(private val reader: CloudReader, private val cache: SegmentCache, private val privateFolder: (String) -> Boolean = { false }, private val now: (...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved` | class | `class Saved(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved()` | constructor | `Saved(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved.rows` | val | `PackedRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved.health` | val | `LibraryHealth` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Saved.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit` | sealed interface | `interface Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done` | class | `class Done(...) : Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done()` | constructor | `Done(val rows: PackedRows, val health: LibraryHealth, val savedAtMs: Long, val stats: IndexStats)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.rows` | val | `PackedRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.health` | val | `LibraryHealth` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Done.stats` | val | `IndexStats` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Offline` | class | `class Offline(...) : Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Offline()` | constructor | `Offline(val saved: Saved?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Offline.saved` | val | `Saved?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered` | class | `class NeedsMetered(...) : Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered()` | constructor | `NeedsMetered(val estimateBytes: Long, val saved: Saved?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered.estimateBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.NeedsMetered.saved` | val | `Saved?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Refused` | class | `class Refused(...) : Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Refused()` | constructor | `Refused(val why: CloudWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Refused.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Unreachable` | class | `class Unreachable(...) : Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Unreachable()` | constructor | `Unreachable(val saved: Saved?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Unreachable.saved` | val | `Saved?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.Visit.Closed` | data object | `object Closed : Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.saved` | fun | `fun saved(): Saved?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.visit` | fun | `fun visit(allowMetered: Boolean, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, partial: ((PackedRows) -> Unit)? = null): Visit` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.entry` | fun | `fun entry(id: String): CloudEntry?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.entryOrThrow` | fun | `fun entryOrThrow(id: String): CloudEntry?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.olderCopies` | fun | `fun olderCopies(id: String): List<CloudEntry>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.contents` | fun | `fun contents(): ContentIds?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.LANES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryIndex.kt` | `LibraryIndex.IN_MEMORY_MAX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `LibraryRestoreList` | class | `class LibraryRestoreList(...) : RestoreList` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `LibraryRestoreList()` | constructor | `LibraryRestoreList(private val index: LibraryIndex, private val allowMetered: Boolean)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `ListUnreachable` | class | `class ListUnreachable(...) : IOException("...")` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `ListUnreachable()` | constructor | `ListUnreachable(val why: OpenWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryRestoreList.kt` | `ListUnreachable.why` | val | `OpenWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen` | sealed interface | `interface LibraryOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready` | class | `class Ready(...) : LibraryOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready()` | constructor | `Ready(val reader: CloudReader, val share: ShareTools? = null)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready.reader` | val | `CloudReader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Ready.share` | val | `ShareTools?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Cannot` | class | `class Cannot(...) : LibraryOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Cannot()` | constructor | `Cannot(val why: CloudWhy)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryOpen.Cannot.why` | val | `CloudWhy` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts` | interface | `interface LibraryParts` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.open` | fun | `fun open(scope: CoroutineScope): LibraryOpen` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.index` | fun | `fun index(reader: CloudReader): LibraryIndex` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.thumbs` | fun | `fun thumbs(reader: CloudReader, takenOf: (String) -> Long?): ThumbStore` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.originals` | fun | `fun originals(reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.match` | fun | `fun match(reader: CloudReader): LocalMatch?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.forgetSaved` | fun | `fun forgetSaved()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.clearSavedCopies` | fun | `fun clearSavedCopies()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryParts.shareList` | fun | `fun shareList(keys: CloudKeys, stamp: String): ShareList?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit()` | constructor | `LibraryVisit(private val parts: LibraryParts, private val log: CoreLog = CoreLog.None, private val now: () -> Long = System::currentTimeMillis)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/LibraryVisit.kt` | `LibraryVisit.WARM_ID` | val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PackedRows.kt` | `PackedRows` | class | `class PackedRows internal constructor(...) : LibraryRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PackedRows.kt` | `PackedRows.withOnPhone` | fun | `fun withOnPhone(onPhone: Collection<String>): PackedRows` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PackedRows.kt` | `PackedRows.memoryBytes` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `LocalCopies` | fun interface | `interface LocalCopies` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `LocalCopies.uriOf` | fun | `fun uriOf(id: String): String?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone` | class | `class SessionPhone(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone()` | constructor | `SessionPhone(phone: () -> PhoneSide, private val records: () -> Map<String, BackupRecord>, idOf: (BackupSource) -> String, private val address: (BackupSource...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone.copies` | val | `LocalCopies` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone.match` | fun | `fun match(): LocalMatch?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/PhoneCopies.kt` | `SessionPhone.FRESH_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore` | class | `class SealedStore(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore()` | constructor | `SealedStore(private val root: File, private val stamp: String, private val capBytes: () -> Long, private val freeBytes: () -> Long, private val now: () -> Lo...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.head` | fun | `fun head(id: String, objectLength: Long): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.hasHead` | fun | `fun hasHead(id: String, objectLength: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.has` | fun | `fun has(id: String, index: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.chunk` | fun | `fun chunk(id: String, index: Long): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.putHead` | fun | `fun putHead(id: String, head: ByteArray, objectLength: Long, takenMs: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.putChunk` | fun | `fun putChunk(id: String, index: Long, sealed: ByteArray, offset: Int, length: Int): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.dropChunk` | fun | `fun dropChunk(id: String, index: Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.dropChunk` | fun | `fun dropChunk(id: String, index: Long, header: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.forget` | fun | `fun forget(id: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.open` | fun | `fun open(id: String): AutoCloseable` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sweep` | fun | `fun sweep()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.saved` | fun | `fun saved(): SavedCopies` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sweptSaved` | fun | `fun sweptSaved(): SavedCopies` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.DIR` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.INDEX` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sealedLength` | fun | `fun sealedLength(objectLength: Long, index: Long): Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.of` | fun | `fun of(root: File, stamp: String, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis, log: CoreLog = CoreLog.None): Sea...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.dropOthers` | fun | `fun dropOthers(root: File, stamp: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.sweepAll` | fun | `fun sweepAll(root: File, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.savedOf` | fun | `fun savedOf(root: File, stamp: String, capBytes: () -> Long, freeBytes: () -> Long, now: () -> Long = System::currentTimeMillis): SavedCopies` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.clearAll` | fun | `fun clearAll(root: File)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SealedStore.kt` | `SealedStore.forgetAll` | fun | `fun forgetAll(root: File)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache` | class | `class SegmentCache(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache()` | constructor | `SegmentCache(private val root: File, private val stamp: String, private val log: CoreLog = CoreLog.None, private val freeBytes: () -> Long)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest` | class | `class Manifest(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest()` | constructor | `Manifest(val names: List<Pair<String, Long>>, val strays: Int, val savedAtMs: Long, val cut: Boolean = false, val tooBig: Map<String, Long> = emptyMap())` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.names` | val | `List<Pair<String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.strays` | val | `Int` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.savedAtMs` | val | `Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.cut` | val | `Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.Manifest.tooBig` | val | `Map<String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.read` | fun | `fun read(name: String): ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.has` | fun | `fun has(name: String, size: Long): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.save` | fun | `fun save(name: String, bytes: ByteArray): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.saved` | fun | `fun saved(): Set<String>` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.bytes` | fun | `fun bytes(): Long` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.retain` | fun | `fun retain(listed: Map<String, Long>)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.drop` | fun | `fun drop(name: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.manifest` | fun | `fun manifest(): Manifest?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.remember` | fun | `fun remember(manifest: Manifest): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.ROOT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.MAX_SEGMENT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.MIN_FREE_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/SegmentCache.kt` | `SegmentCache.forget` | fun | `fun forget(root: File)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore` | class | `class ThumbStore(...) : ThumbSource` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore()` | constructor | `ThumbStore(private val reader: CloudReader, private val root: File, private val capBytes: Long = CAP_BYTES, private val freeBytes: () -> Long, private val no...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.clear` | fun | `fun clear()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.DIR` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.CAP_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.TRIM_TO_PERCENT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.MAX_SEALED` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.MIN_FREE_BYTES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.LANES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.METERED_LANES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.RECENT` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/library/ThumbStore.kt` | `ThumbStore.forget` | fun | `fun forget(root: File)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `How` | enum class | `class How` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch` | class | `class LocalMatch(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch()` | constructor | `LocalMatch(private val phone: PhoneSide, records: Map<String, BackupRecord>, private val idOf: (BackupSource) -> String, private val cap: Int = CANDIDATES)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.isHereCheaply` | fun | `fun isHereCheaply(id: String): Boolean` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.place` | fun | `fun place(entry: CloudEntry, byContent: Boolean): PhonePlace` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.find` | fun | `fun find(entry: CloudEntry): Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.matchDownloaded` | fun | `fun matchDownloaded(entry: CloudEntry, sha256: String): Found` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.recorded` | fun | `fun recorded(record: BackupRecord)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.CANDIDATES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/LocalMatch.kt` | `LocalMatch.TRIES` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `ChunkBucket` | class | `class ChunkBucket(...) : BucketReader` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `ChunkBucket()` | constructor | `ChunkBucket(private val reader: CloudReader, private val reads: BucketReads = reader.reads)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreEngine.kt` | `ChunkBucket.idOf` | fun | `fun idOf(source: BackupSource): String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreList.kt` | `RestoreList` | fun interface | `interface RestoreList` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/restore/RestoreList.kt` | `RestoreList.entry` | fun | `fun entry(id: String): CloudEntry?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ServiceRegistrar.kt` | `ServiceRegistrar()` | constructor | `ServiceRegistrar(private val gateway: ShareDoor, private val log: CoreLog = CoreLog.None)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning` | class | `class ShareSigning(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning()` | constructor | `ShareSigning(val credentials: BucketCredentials, val region: String, val host: String, val bucket: String, val prefix: String)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.credentials` | val | `BucketCredentials` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.region` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.host` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.bucket` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareSigning.prefix` | val | `String` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools` | class | `class ShareTools(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools()` | constructor | `ShareTools(val writer: ShareWriter, val signing: ShareSigning)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools.writer` | val | `ShareWriter` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareTools.signing` | val | `ShareSigning` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareWriter` | fun interface | `interface ShareWriter` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareWriter.put` | fun | `fun put(name: String, bytes: ByteArray)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator` | class | `class ShareCreator(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator()` | constructor | `ShareCreator(private val reader: CloudReader, private val writer: ShareWriter, private val signing: ShareSigning, private val registrar: ShareRegistrar?, pri...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator.create` | fun | `fun create(request: ShareRequest, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }): ShareCreated` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator.fallBack` | fun | `fun fallBack(failed: ShareRegistrationFailed, request: ShareRequest, progress: (done: Int, total: Int) -> Unit = { _, _ -> }, stop: () -> Boolean = { false }...` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareCreator.kt` | `ShareCreator.CANCEL_WAIT_MS` | const val | `(inferred)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders` | sealed interface | `interface ItemHeaders` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts` | class | `class Salts(...) : ItemHeaders` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts()` | constructor | `Salts(val original: ByteArray, val thumb: ByteArray?)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts.original` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Salts.thumb` | val | `ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Missing` | data object | `object Missing : ItemHeaders` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemHeaders.Damaged` | data object | `object Damaged : ItemHeaders` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys` | class | `class ItemKeys internal constructor(...)` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys.original` | val | `ByteArray` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys.thumb` | val | `ByteArray?` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareHeaders.kt` | `ItemKeys.wipe` | fun | `fun wipe()` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList()` | constructor | `ShareList(private val file: File, private val keys: CloudKeys, stamp: String, private val sync: (FileOutputStream) -> Unit = { it.fd.sync() })` |
| `cloudcore/com/markfoundry/sealedbucket/backup/cloud/share/ShareList.kt` | `ShareList.add` | fun | `fun add(record: ShareRecord)` |
