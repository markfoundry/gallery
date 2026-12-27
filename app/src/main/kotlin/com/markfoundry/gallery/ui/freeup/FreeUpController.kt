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
import com.markfoundry.gallery.freeup.FreeUpSummary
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
    private val settleEveryMs: Long = SETTLE_EVERY_MS,
    private val maxSettleReads: Int = MAX_SETTLE_READS,
) {
    private val state = MutableStateFlow(FreeUpUi())
    val ui: StateFlow<FreeUpUi> = state

    private var watch: Job? = null
    private var loading: Job? = null
    private var seeded = false
    private var settling: Job? = null
    private var following: Job? = null
    private val stopMove = AtomicBoolean(false)

    /** What the engine is handed instead of [requests] itself: it looks the requests up at each call ([ForwardingRequests]). */
    private val forwarding: TrashRequests = ForwardingRequests(requests)

    val step: FreeUpStep get() = FreeUpPages.stepOf(state.value)

    // ---- Opening and closing the screen ----

    /**
     * The screen is on: watch the check, settle what a kill or a late answer left, read the engine. Safe to call again (a second screen, a
     * rotation, coming back from Trash): every call settles again (from MediaStore and the bytes), so what was emptied or restored
     * meanwhile shows. It sends no request: the Restore of a photo that changed while it was moved is the shell's start-up step
     * (`rememberMediaActions`), which says why first; a Restore from here would raise Android's dialog with no word of why.
     */
    fun open() {
        if (watch == null) {
            watch = scope.launch { engine.checkState().collect { onCheck(it) } }
        }
        if (settling?.isActive == true) return
        settling = scope.launch { settle() }
    }

    /** One settle and one read. A move of this process is left to itself: the engine answers busy to a recovery then. */
    private suspend fun settle() {
        if (state.value.move == null) {
            try {
                engine.recover(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "settle: recover failed ${e.javaClass.simpleName}")
            }
        }
        load()
    }

    /**
     * While photos wait for Android's answer ([FreeUpSummary.moving]) read again every few seconds, so the screen shows where they ended
     * up without being left and opened. A bounded number of times, and not at all after [close].
     */
    private fun followMoving() {
        val s = state.value
        if (s.summary.moving <= 0 || s.move != null || following?.isActive == true || watch == null) return
        following = scope.launch {
            repeat(maxSettleReads) {
                delay(settleEveryMs)
                settle()
                if (state.value.summary.moving <= 0) return@launch
            }
        }
    }

    /** The screen left the composition: stop watching. A move in flight goes on (its result is waiting when the screen is back). */
    fun close() {
        watch?.cancel()
        watch = null
        following?.cancel()
        following = null
    }

    /** Reads the engine again (latest read wins). */
    fun refresh() {
        loading?.cancel()
        loading = scope.launch { load() }
    }

    /**
     * Once a process: the choices of the last check (the ones a move uses) prefill the options and say what its copies were checked for,
     * so after a restart Choose shows them, and the confirm says what they include, instead of the first choices and a guess. A choice
     * made on the screen before this read stays.
     */
    private suspend fun seedOptions() {
        if (seeded) return
        seeded = true
        val saved = try {
            engine.savedOptions()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "seedOptions: the last choices could not be read ${e.javaClass.simpleName}")
            null
        } ?: return
        change { it.copy(options = if (it.options == FreeUpOptions()) saved else it.options, checkedWith = it.checkedWith ?: saved) }
    }

    private suspend fun load() {
        seedOptions()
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
        val name = driveName()
        val manageNow = manage()
        change {
            val result = it.result?.takeIf { r -> it.move != null || r.moved == 0 || summary.inTrash > 0 || summary.moving > 0 }
            it.copy(
                loaded = true,
                driveName = name,
                offer = offer,
                refusal = refusal,
                couldNotRead = offer == null && refusal == null,
                summary = summary,
                manage = manageNow,
                result = result,
                nowMs = clock(),
            )
        }
        followMoving()
    }

    /**
     * Every change to the state goes through here: the confirm is up only while the page that shows it is the one in front (Ready, with
     * copies to move), so a confirm hidden by a check, a refusal or a result is gone, and never comes back by itself.
     */
    private fun change(f: (FreeUpUi) -> FreeUpUi) {
        state.update { old ->
            val next = f(old)
            if (next.confirming && !(FreeUpPages.stepOf(next) == FreeUpStep.READY && next.summary.verified > 0)) next.copy(confirming = false) else next
        }
    }

    private fun onCheck(c: FreeUpCheckState) {
        val before = state.value
        // Only a check seen running can have ended now: a finished one from earlier (WorkManager keeps its output) says nothing new.
        val ended = before.check.active && !c.active
        change { it.copy(check = c, starting = it.starting && !c.active) }
        if (ended) {
            // A check that was refused on its own account (the drive was not there when its worker looked) says so once.
            if (c.lastEnd == CheckEnd.REFUSED && c.refusal != null) change { it.copy(refusal = c.refusal) }
            refresh()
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
        if (state.value.folders != folders) change { it.copy(folders = folders) }
    }

    private fun options(change: (FreeUpOptions) -> FreeUpOptions) {
        val next = change(state.value.options)
        if (next == state.value.options) return
        change { it.copy(options = next) }
        refresh()
    }

    // ---- The check ----

    /** "Check N copies": the one place the drive is asked (its root, once); then the worker starts. */
    fun check() {
        val s = state.value
        if (s.busy || s.starting || s.check.active || s.move != null) return
        if ((s.offer?.count ?: 0) <= 0) return
        change { it.copy(busy = true, notice = null) }
        scope.launch {
            try {
                val refusal = engine.refusal()
                if (refusal != null) {
                    change { it.copy(refusal = refusal, couldNotRead = false) }
                    return@launch
                }
                // What the check is started with is what its copies are checked for: the confirm says it (favorites, private folders).
                change { it.copy(starting = true, checkedWith = it.options) }
                engine.startCheck(state.value.options)
                scope.launch {
                    // The worker has had time to show itself: if it did not, the Check button is there again.
                    delay(startWaitMs)
                    change { if (it.check.active) it else it.copy(starting = false) }
                    refresh()
                }
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    fun stopCheck() {
        engine.stopCheck()
        change { it.copy(starting = false) }
    }

    /** "Try again" on a refusal: asks again (the drive's root, once), and reads the numbers if it is fine now. */
    fun tryAgain() {
        if (state.value.busy) return
        change { it.copy(busy = true) }
        scope.launch {
            try {
                val refusal = engine.refusal()
                change { it.copy(refusal = refusal, couldNotRead = false) }
                if (refusal == null) load()
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    // ---- Moving ----

    /**
     * "Move N to Trash": shows the confirm. Nothing moves yet. From a result ("Move to Trash" after a no, "Go on" after Stop, "Try again")
     * the result is let go first, so the confirm is built by the Ready page like any other: the checked copies that are left are what
     * the confirm is about, and it comes up only for a tap, never by itself later.
     */
    fun askMove() {
        change {
            if (it.busy || it.move != null || it.summary.verified <= 0) it else it.copy(confirming = true, result = null, choosing = false, notice = null)
        }
    }

    fun cancelMove() {
        change { it.copy(confirming = false) }
    }

    /** The confirm's "Move to Trash". Does nothing unless the confirm is up, and nothing while a move runs. */
    fun confirmMove() {
        val s = state.value
        if (!s.confirming || s.move != null || s.busy) return
        stopMove.set(false)
        change { it.copy(confirming = false, move = MoveRun(0, s.summary.verified), result = null, choosing = false, notice = null) }
        scope.launch {
            val result = try {
                engine.move(forwarding, stop = { stopMove.get() }, progress = { p -> change { it.copy(move = it.move?.copy(moved = p.moved, total = p.total)) } })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Whatever happened, the journal and MediaStore know: what is in Trash now is read, not assumed to be nothing.
                Log.w(TAG, "confirmMove: the move failed ${e.javaClass.simpleName}")
                afterFailure(s.summary)
            }
            change { it.copy(move = null, result = result) }
            load()
        }
    }

    /** The result of a move that threw: no answer yet, with what is in Trash now that was not before. */
    private suspend fun afterFailure(before: FreeUpSummary): MoveResult {
        val now = try {
            engine.summary()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return MoveResult(MoveEnd.NO_ANSWER)
        }
        return MoveResult(
            MoveEnd.NO_ANSWER,
            moved = (now.inTrash - before.inTrash).coerceAtLeast(0),
            movedBytes = (now.inTrashBytes - before.inTrashBytes).coerceAtLeast(0),
            trashEndsSec = now.trashEndsSec,
            waiting = now.moving,
        )
    }

    /** Stop (and Back while moving): the move ends after the batch it is on. */
    fun requestStop() {
        if (state.value.move == null) return
        stopMove.set(true)
        change { it.copy(move = it.move?.copy(stopping = true)) }
    }

    /**
     * Back, from the system or from the top bar: while photos are moving it stops after the batch and the screen stays until the move
     * has ended (true); otherwise it is not this one's to handle (false).
     */
    fun back(): Boolean {
        if (state.value.move == null) return false
        requestStop()
        return true
    }

    /** "Put them back": the items of the move just seen leave Trash again, through the engine. */
    fun putBack() {
        val s = state.value
        val batch = s.result?.batch.orEmpty()
        if (batch.isEmpty() || s.busy || s.move != null) return
        change { it.copy(busy = true) }
        scope.launch {
            try {
                val r = engine.putBack(forwarding, batch)
                // Some still in Trash (a request declined, Android takes 200 a time) or the engine busy: the result stays, with its button,
                // so a second tap puts back the rest.
                val more = r.busy || r.stillInTrash > 0
                change {
                    it.copy(
                        result = if (more) it.result else null,
                        choosing = if (more) it.choosing else false,
                        notice = FreeUpText.putBackDone(r),
                        // A busy engine says nothing of the items: the last count it gave is kept.
                        putBackBatch = batch,
                        putBackLeft = if (r.busy) it.putBackLeft else r.stillInTrash,
                    )
                }
                load()
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    /**
     * The answer of Android's permission dialog for photo locations (asked from "Allow photo locations"). Granted: ask the engine again,
     * and let go of a result that ended because the access was gone. Not granted: the next button is the phone's settings page.
     */
    fun locationAnswered(granted: Boolean) {
        change { it.copy(locationAsked = !granted, result = it.result?.takeUnless { r -> granted && r.end == MoveEnd.LOCATION_ACCESS_LOST }) }
        tryAgain()
    }

    fun backUpAgain() {
        if (state.value.busy) return
        change { it.copy(busy = true) }
        scope.launch {
            try {
                val n = engine.backUpAgain()
                change { it.copy(notice = FreeUpText.backingUpAgain(n)) }
                load()
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    fun chooseAgain() = change { it.copy(choosing = true) }

    fun seeChecked() = change { it.copy(choosing = false) }

    /** "Done" on the result. */
    fun dismiss() = change { it.copy(result = null, choosing = false, notice = null, confirming = false) }

    suspend fun noMatches(): List<FreeUpRecord> = engine.noMatches()

    suspend fun freed(): List<FreeUpRecord> = engine.freed()

    /**
     * What a button does here. True when the controller handled it; false for the ones that leave the screen (Trash, the Back up page,
     * the Vault, the system pages and permission dialogs, Freed up, Show them), which the screen handles.
     */
    fun perform(action: FreeUpAction): Boolean {
        val here = step
        when (action) {
            FreeUpAction.CHECK -> check()
            FreeUpAction.STOP_CHECK -> stopCheck()
            // After a restart the choices on the screen are the first ones again, not the ones the check was started with: Ready does not
            // start a check from them, it shows them (Choose) first.
            FreeUpAction.GO_ON -> when (here) {
                FreeUpStep.RESULT -> askMove()
                FreeUpStep.READY -> chooseAgain()
                else -> check()
            }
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
            FreeUpAction.OPEN_VAULT, FreeUpAction.SETTINGS_PAGE, FreeUpAction.ALLOW_LOCATION, FreeUpAction.ALLOW_MEDIA_MANAGEMENT, FreeUpAction.DRIVES,
            -> return false
        }
        return true
    }

    private companion object {
        const val TAG = "FreeUpScreen"
        const val START_WAIT_MS = 5_000L

        /** How often, and how many times at the most, the page reads again while photos wait for Android's answer. */
        const val SETTLE_EVERY_MS = 4_000L
        const val MAX_SETTLE_READS = 45
    }
}
