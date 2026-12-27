package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpKinds
import com.markfoundry.gallery.freeup.FreeUpLimits
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRecord
import com.markfoundry.gallery.freeup.FreeUpRefusal
import com.markfoundry.gallery.freeup.MoveEnd
import com.markfoundry.gallery.freeup.MoveResult
import com.markfoundry.gallery.freeup.TrashRequests
import com.markfoundry.gallery.log.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the Free up space screens do (design 2.3). It holds the choices, the confirm and the result of a move seen in this session;
 * everything else is read from [FreeUpEngine] again at every step, because the engine's journal is the truth (docs/FREE_UP_SPACE.md,
 * "States and kill points"): a screen that is rotated, left, killed or tapped twice rebuilds from it.
 *
 * Two rules the guard tests keep:
 * - Nothing moves unless the confirm was shown first: [confirmMove] does nothing when [FreeUpUi.confirming] is false.
 * - The only call that can move a photo is [FreeUpEngine.move], from [confirmMove]. A second tap while one runs is ignored here, and the
 *   engine refuses it too ([MoveEnd.BUSY]).
 *
 * Plain Kotlin on purpose (the JVM tests drive it with a fake engine): [scope] outlives the screen, so a move is not cut off by leaving
 * it; [requests] is asked at every call for the shell's requests as they are now (the activity can be made again while this lives).
 */
class FreeUpController(
    private val engine: FreeUpEngine,
    private val requests: () -> TrashRequests,
    private val scope: CoroutineScope,
    private val driveName: suspend () -> String,
    private val manage: () -> ManageStatus,
    private val clock: () -> Long = System::currentTimeMillis,
    private val startWaitMs: Long = START_WAIT_MS,
) {
    private val state = MutableStateFlow(FreeUpUi())
    val ui: StateFlow<FreeUpUi> = state

    private var watch: Job? = null
    private var loading: Job? = null
    private var recovered = false
    private val stopMove = AtomicBoolean(false)

    val step: FreeUpStep get() = FreeUpPages.stepOf(state.value)

    // ---- Opening and closing the screen ----

    /** The screen is on: watch the check, settle what a kill left, read the engine. Safe to call again (a second screen, a rotation). */
    fun open() {
        if (watch == null) {
            watch = scope.launch { engine.checkState().collect { onCheck(it) } }
        }
        if (!recovered) {
            recovered = true
            scope.launch {
                try {
                    // Reads MediaStore and the bytes; the only request it may send is a Restore for an item whose bytes in Trash changed.
                    engine.recover(requests())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "open: recover failed ${e.javaClass.simpleName}")
                }
                load()
            }
        } else {
            refresh()
        }
    }

    /** The screen left the composition: stop watching. A move in flight goes on (its result is waiting when the screen is back). */
    fun close() {
        watch?.cancel()
        watch = null
    }

    /** Reads the engine again (latest read wins). */
    fun refresh() {
        loading?.cancel()
        loading = scope.launch { load() }
    }

    private suspend fun load() {
        val options = state.value.options
        // The Choose numbers come from the ledger and the library: the drive is asked only when they cannot be had, or on the Check tap.
        val offer = engine.offer(options)
        val keep = state.value.refusal == FreeUpRefusal.NOT_CONNECTED
        val refusal = when {
            offer == null -> engine.refusal()
            keep -> FreeUpRefusal.NOT_CONNECTED
            else -> null
        }
        val summary = engine.summary()
        state.update {
            val result = it.result?.takeIf { r -> it.move != null || r.moved == 0 || summary.inTrash > 0 || summary.moving > 0 }
            it.copy(
                loaded = true,
                driveName = driveName(),
                offer = offer,
                refusal = refusal,
                couldNotRead = offer == null && refusal == null,
                summary = summary,
                manage = manage(),
                result = result,
                nowMs = clock(),
            )
        }
    }

    private fun onCheck(c: FreeUpCheckState) {
        val before = state.value
        // Only a check seen running can have ended now: a finished one from earlier (WorkManager keeps its output) says nothing new.
        val ended = before.check.active && !c.active
        state.update { it.copy(check = c, starting = it.starting && !c.active) }
        if (ended) {
            // A check that was refused on its own account (the drive was not there when its worker looked) says so once.
            if (c.lastEnd == CheckEnd.REFUSED && c.refusal != null) state.update { it.copy(refusal = c.refusal) }
            refresh()
        }
    }

    /** A move seen before the process died: kept only while its items are still in Trash, so "Put them back" has something to put back. */
    fun restoreResult(saved: MoveResult?) {
        if (saved == null || saved.moved <= 0 || saved.batch.isEmpty()) return
        scope.launch {
            val summary = engine.summary()
            if (summary.inTrash <= 0) return@launch
            state.update { if (it.result == null && it.move == null) it.copy(result = saved) else it }
        }
    }

    // ---- The choices ----

    fun setAge(days: Int) = options { it.copy(ageDays = days.coerceAtLeast(FreeUpLimits.MIN_AGE_DAYS)) }

    fun setKinds(kinds: FreeUpKinds) = options { it.copy(kinds = kinds) }

    /** [chosen] null: every backed-up folder. */
    fun setFolders(chosen: Set<String>?) = options { it.copy(folders = chosen) }

    fun setIncludeFavourites(include: Boolean) = options { it.copy(includeFavourites = include) }

    fun setIncludePrivate(include: Boolean) = options { it.copy(includePrivate = include) }

    fun setFolderList(folders: List<FolderChoice>) {
        if (state.value.folders != folders) state.update { it.copy(folders = folders) }
    }

    private fun options(change: (FreeUpOptions) -> FreeUpOptions) {
        val next = change(state.value.options)
        if (next == state.value.options) return
        state.update { it.copy(options = next) }
        refresh()
    }

    // ---- The check ----

    /** "Check N copies": the one place the drive is asked (its root, once); then the worker starts. */
    fun check() {
        val s = state.value
        if (s.busy || s.starting || s.check.active || s.move != null) return
        if ((s.offer?.count ?: 0) <= 0) return
        state.update { it.copy(busy = true, notice = null) }
        scope.launch {
            try {
                val refusal = engine.refusal()
                if (refusal != null) {
                    state.update { it.copy(refusal = refusal, couldNotRead = false) }
                    return@launch
                }
                state.update { it.copy(starting = true) }
                engine.startCheck(state.value.options)
                scope.launch {
                    // The worker has had time to show itself: if it did not, the Check button is there again.
                    delay(startWaitMs)
                    state.update { if (it.check.active) it else it.copy(starting = false) }
                    refresh()
                }
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun stopCheck() {
        engine.stopCheck()
        state.update { it.copy(starting = false) }
    }

    /** "Try again" on a refusal: asks again (the drive's root, once), and reads the numbers if it is fine now. */
    fun tryAgain() {
        if (state.value.busy) return
        state.update { it.copy(busy = true) }
        scope.launch {
            try {
                val refusal = engine.refusal()
                state.update { it.copy(refusal = refusal, couldNotRead = false) }
                if (refusal == null) load()
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    // ---- Moving ----

    /** "Move N to Trash": shows the confirm. Nothing moves yet. */
    fun askMove() {
        val s = state.value
        if (s.busy || s.move != null || s.summary.verified <= 0) return
        state.update { it.copy(confirming = true) }
    }

    fun cancelMove() {
        state.update { it.copy(confirming = false) }
    }

    /** The confirm's "Move to Trash". Does nothing unless the confirm is up, and nothing while a move runs. */
    fun confirmMove() {
        val s = state.value
        if (!s.confirming || s.move != null || s.busy) return
        stopMove.set(false)
        state.update { it.copy(confirming = false, move = MoveRun(0, s.summary.verified), result = null, choosing = false, notice = null) }
        scope.launch {
            val result = try {
                engine.move(requests(), stop = { stopMove.get() }, progress = { p -> state.update { it.copy(move = it.move?.copy(moved = p.moved, total = p.total)) } })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Whatever happened, the journal and MediaStore know: the next read says it.
                Log.w(TAG, "confirmMove: the move failed ${e.javaClass.simpleName}")
                MoveResult(MoveEnd.NO_ANSWER)
            }
            state.update { it.copy(move = null, result = result) }
            load()
        }
    }

    /** Stop (and Back while moving): the move ends after the batch it is on. */
    fun requestStop() {
        if (state.value.move == null) return
        stopMove.set(true)
        state.update { it.copy(move = it.move?.copy(stopping = true)) }
    }

    /** "Put them back": the items of the move just seen leave Trash again, through the engine. */
    fun putBack() {
        val s = state.value
        val batch = s.result?.batch.orEmpty()
        if (batch.isEmpty() || s.busy || s.move != null) return
        state.update { it.copy(busy = true) }
        scope.launch {
            try {
                val n = engine.putBack(requests(), batch)
                state.update { it.copy(result = null, choosing = false, notice = FreeUpText.putBackDone(n)) }
                load()
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun backUpAgain() {
        if (state.value.busy) return
        state.update { it.copy(busy = true) }
        scope.launch {
            try {
                val n = engine.backUpAgain()
                state.update { it.copy(notice = FreeUpText.backingUpAgain(n)) }
                load()
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }

    fun chooseAgain() = state.update { it.copy(choosing = true) }

    fun seeChecked() = state.update { it.copy(choosing = false) }

    /** "Done" on the result. */
    fun dismiss() = state.update { it.copy(result = null, choosing = false, notice = null, confirming = false) }

    suspend fun noMatches(): List<FreeUpRecord> = engine.noMatches()

    suspend fun freed(): List<FreeUpRecord> = engine.freed()

    /**
     * What a button does here. True when the controller handled it; false for the ones that leave the screen (Trash, the Back up page,
     * the Vault, the system pages, Freed up, Show them), which the screen handles.
     */
    fun perform(action: FreeUpAction): Boolean {
        val here = step
        when (action) {
            FreeUpAction.CHECK -> check()
            FreeUpAction.STOP_CHECK -> stopCheck()
            FreeUpAction.GO_ON -> if (here == FreeUpStep.RESULT) askMove() else check()
            FreeUpAction.TRY_AGAIN -> if (here == FreeUpStep.RESULT) askMove() else tryAgain()
            FreeUpAction.MOVE -> askMove()
            FreeUpAction.CONFIRM_MOVE -> confirmMove()
            FreeUpAction.CANCEL_MOVE -> cancelMove()
            FreeUpAction.STOP_MOVE -> requestStop()
            FreeUpAction.PUT_BACK -> putBack()
            FreeUpAction.BACK_UP_AGAIN -> backUpAgain()
            FreeUpAction.CHOOSE_AGAIN -> chooseAgain()
            FreeUpAction.SEE_CHECKED -> seeChecked()
            FreeUpAction.DONE -> dismiss()
            FreeUpAction.OPEN_TRASH, FreeUpAction.SHOW_THEM, FreeUpAction.FREED_UP, FreeUpAction.BACK_UP_PHOTOS, FreeUpAction.BACK_UP_NOW,
            FreeUpAction.OPEN_VAULT, FreeUpAction.SETTINGS_PAGE, FreeUpAction.ALLOW_MEDIA_MANAGEMENT, FreeUpAction.DRIVES,
            -> return false
        }
        return true
    }

    private companion object {
        const val TAG = "FreeUpScreen"
        const val START_WAIT_MS = 5_000L
    }
}
