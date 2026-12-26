package com.markfoundry.gallery.vault

import com.markfoundry.gallery.icon.IconSwitchHold
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The state holder for vault screens: the [Vault]'s own state plus the one long task that can run at a
 * time (import from the library, export, import of an export file), with progress, Stop, and its result.
 * Key derivation and file work run on [io]; results land in [task] for the UI to show.
 */
class VaultController(
    val vault: Vault,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    sealed interface Task {
        data object Idle : Task

        data class Importing(val progress: ImportProgress?) : Task

        data class Imported(val result: ImportResult) : Task

        data class Exporting(val bytesDone: Long, val bytesTotal: Long) : Task

        data class Exported(val outcome: ExportOutcome) : Task

        data class ReadingFile(val bytesDone: Long, val bytesTotal: Long) : Task

        data class FileImported(val result: FileImportResult) : Task

        /** [keepInVault]: "Export a copy" (the items stay in the vault) rather than "Move out". */
        data class MovingOut(val done: Int, val total: Int, val keepInVault: Boolean = false) : Task

        data class MovedOut(val result: MoveOutResult, val keepInVault: Boolean = false) : Task
    }

    /** Whether a long task was started, or refused because another one is still running. */
    enum class Start { STARTED, BUSY }

    val state: StateFlow<VaultState> get() = vault.state
    val config: StateFlow<VaultConfig> get() = vault.config

    private val _task = MutableStateFlow<Task>(Task.Idle)
    val task: StateFlow<Task> = _task.asStateFlow()

    private val stopRequested = AtomicBoolean(false)
    private var running: Job? = null

    val isBusy: Boolean get() = running?.isActive == true

    suspend fun beginSetup(pin: String, confirm: String): SetupStart = withContext(io) { vault.beginSetup(pin, confirm) }

    suspend fun finishSetup(draft: SetupDraft, lastFour: String): Boolean = withContext(io) { vault.finishSetup(draft, lastFour) }

    suspend fun unlockWithPin(pin: String): UnlockResult = withContext(io) { vault.unlockWithPin(pin) }

    suspend fun unlockWithRecoveryCode(text: String): UnlockResult = withContext(io) { vault.unlockWithRecoveryCode(text) }

    suspend fun changePin(currentPin: String?, pin: String, confirm: String): Vault.PinChange =
        withContext(io) { vault.changePin(currentPin, pin, confirm) }

    suspend fun newRecoveryCode(currentPin: String): Vault.PinGated<RecoveryDraft> = withContext(io) { vault.newRecoveryCode(currentPin) }

    suspend fun confirmRecoveryCode(draft: RecoveryDraft, lastFour: String): Boolean = withContext(io) { vault.confirmRecoveryCode(draft, lastFour) }

    suspend fun pendingCodeNote(): Vault.CodeNote? = withContext(io) { vault.pendingCodeNote() }

    suspend fun clearCodeNote(shown: Vault.CodeNote) = withContext(io) { vault.clearCodeNote(shown) }

    suspend fun confirmPin(currentPin: String): Vault.PinGated<Unit> = withContext(io) { vault.confirmPin(currentPin) }

    /** "Start a new Vault" from the damaged page; false when the vault is not damaged. */
    suspend fun discardDamaged(): Boolean = withContext(io) { vault.discardDamaged() }

    suspend fun deleteVault(currentPin: String): Vault.PinGated<Unit> = withContext(io) {
        stop()
        vault.deleteVault(currentPin)
    }

    fun lock() {
        stop()
        vault.lock()
    }

    /** Moves [items] into the vault. The auto-lock is held only while the system Trash dialog may be up. */
    fun import(items: List<ImportCandidate>, source: ImportSource, trasher: OriginalsTrasher, space: SpaceProbe) =
        launchImport(source, trasher, space) { job, onProgress, stop -> job.start(items, onProgress, stop) }

    fun resumeImport(source: ImportSource, trasher: OriginalsTrasher, space: SpaceProbe) =
        launchImport(source, trasher, space) { job, onProgress, stop -> job.resume(onProgress, stop) }

    /** "Leave them". */
    suspend fun abandonImport(source: ImportSource, trasher: OriginalsTrasher, space: SpaceProbe): ImportResult =
        withContext(io) { vault.importer(source, trasher, space).abandon() }

    /** [onFailed] runs when the file is not a good export (failed or stopped), for example to delete it. */
    fun export(open: () -> OutputStream, reopen: () -> InputStream, phrase: CharArray? = null, onFailed: () -> Unit = {}) = launchTask {
        val total = vault.store?.items?.value?.sumOf { it.sizeBytes } ?: 0L
        var done = 0L
        _task.value = Task.Exporting(0, total)
        val outcome = vault.exportTo(open, reopen, phrase, onBytes = { done += it; _task.value = Task.Exporting(done, total) }, shouldStop = stopRequested::get)
        if (outcome !is ExportOutcome.Saved) onFailed()
        _task.value = Task.Exported(outcome)
    }

    fun importFile(open: () -> InputStream, secret: ExportSecret) = launchTask {
        val total = vault.exportInfo(open)?.bytes ?: 0L
        var done = 0L
        _task.value = Task.ReadingFile(0, total)
        val result = vault.importFile(open, secret, onBytes = { done += it; _task.value = Task.ReadingFile(done, total) }, shouldStop = stopRequested::get)
        _task.value = Task.FileImported(result)
    }

    /** "Move out of Vault" for [items]: verified copies go back to the library, then leave the vault. */
    fun moveOut(items: List<VaultItem>, writer: LibraryWriter) = writeOut(items, writer, keepInVault = false)

    /** "Export a copy": verified plain copies of [items] go to the library; the vault keeps its own. */
    fun copyOut(items: List<VaultItem>, writer: LibraryWriter) = writeOut(items, writer, keepInVault = true)

    /**
     * Deletes [items] for good (there is no Trash in the vault), off the main thread. False when the vault locked before it
     * finished (the pressed Home during a large delete): it stops quietly, the items not reached stay, and the caller says
     * nothing about a result. [beforeEach] is a test hook, see [VaultStore.remove].
     */
    suspend fun delete(items: List<VaultItem>, beforeEach: (uuid: String) -> Unit = {}): Boolean = withContext(io) {
        val store = vault.store ?: return@withContext false
        try {
            store.remove(items.map { it.uuid }, beforeEach)
            true
        } catch (_: VaultLockedException) {
            false
        }
    }

    private fun writeOut(items: List<VaultItem>, writer: LibraryWriter, keepInVault: Boolean) = launchTask {
        val store = vault.store ?: return@launchTask
        var done = 0
        _task.value = Task.MovingOut(0, items.size, keepInVault)
        val counting = LibraryWriter { item -> writer.begin(item).also { _task.value = Task.MovingOut(++done, items.size, keepInVault) } }
        _task.value = Task.MovedOut(moveOut(store, items, counting, stopRequested::get, keepInVault), keepInVault)
    }

    /** Stop the running task at its next safe point (never mid-commit). */
    fun stop() = stopRequested.set(true)

    /** Back to [Task.Idle] after the UI has shown a result. */
    fun dismissResult() {
        if (!isBusy) _task.value = Task.Idle
    }

    private fun launchImport(
        source: ImportSource,
        trasher: OriginalsTrasher,
        space: SpaceProbe,
        block: suspend (ImportJob, (ImportProgress) -> Unit, () -> Boolean) -> ImportResult,
    ) = launchTask {
        // Locked between the tap and this line: nothing was started, so there is nothing to report.
        val job = try {
            vault.importer(source, trasher, space)
        } catch (_: VaultLockedException) {
            return@launchTask
        }
        _task.value = Task.Importing(null)
        var held: AutoLock.Hold? = null
        try {
            val result = try {
                block(
                    job,
                    { p ->
                        if (p.phase == ImportProgress.Phase.TRASHING && held == null) held = vault.holdAutoLock()
                        _task.value = Task.Importing(p)
                    },
                    stopRequested::get,
                )
            } catch (_: VaultLockedException) {
                ImportResult(interrupted = true) // the journal keeps the batch; Resume finishes it
            }
            _task.value = Task.Imported(result)
        } finally {
            vault.releaseAutoLock(held)
        }
    }

    /**
     * Starts [block] unless a task is running (then [Start.BUSY]: the caller says so, nothing is thrown). A lock that
     * lands mid-way ends the task at its next step; one that escapes it leaves [Task.Idle] rather than a stuck page.
     */
    @Synchronized
    private fun launchTask(block: suspend () -> Unit): Start {
        if (isBusy) return Start.BUSY
        stopRequested.set(false)
        // A Vault task lives in the Vault screen's scope: a launcher icon change removes the task and cancels it (docs/ICON.md).
        val hold = IconSwitchHold.take("vault task")
        running = scope.launch(io) {
            try {
                block()
            } catch (_: VaultLockedException) {
                _task.value = Task.Idle
            }
        }.also { job -> job.invokeOnCompletion { hold.release() } }
        return Start.STARTED
    }
}
