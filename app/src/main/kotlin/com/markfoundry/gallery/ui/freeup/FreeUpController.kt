package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.data.ManageStatus
import com.markfoundry.gallery.freeup.CheckEnd
import com.markfoundry.gallery.freeup.CheckMethod
import com.markfoundry.gallery.freeup.FreeUpCheckState
import com.markfoundry.gallery.freeup.FreeUpEngine
import com.markfoundry.gallery.freeup.FreeUpKinds
import com.markfoundry.gallery.freeup.FreeUpLimits
import com.markfoundry.gallery.freeup.FreeUpOptions
import com.markfoundry.gallery.freeup.FreeUpRecord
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
    private val manage: suspend () -> ManageStatus,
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
    private var seeding = false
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
            watch = launchSafely("open", onFailure = {}) { engine.checkState().collect { onCheck(it) } }
        }
        if (settling?.isActive == true) return
        settling = launchSafely("open", onFailure = ::readFailed) { settle() }
    }

    /**
     * Whatever an engine call throws is logged by its class only (never its text: it can name a file) and the state is put right: no
     * button stays busy for ever and no read leaves the page loading, so no engine failure ends the app. [onFailure] says what the
     * user then sees: by default one calm line, for reads the page that offers Try again.
     */
    private fun launchSafely(what: String, onFailure: () -> Unit = ::actionFailed, block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$what: failed ${e.javaClass.simpleName}")
            onFailure()
        }
    }

    private fun actionFailed() = change { it.copy(busy = false, starting = false, notice = FreeUpText.DID_NOT_WORK) }

    private fun readFailed() = change { it.copy(loaded = true, couldNotRead = it.offer == null && it.refusal == null) }

    /** A read after a button that worked: if the read fails the page shows what it knew, or offers Try again when it knew nothing. */
    private suspend fun loadQuietly() {
        try {
            load()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "load: failed ${e.javaClass.simpleName}")
            readFailed()
        }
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
        loadQuietly()
    }

    /**
     * While photos wait for Android's answer ([FreeUpSummary.moving]) read again every few seconds, so the screen shows where they ended
     * up without being left and opened. A bounded number of times, and not at all after [close].
     */
    private fun followMoving() {
        val s = state.value
        if (s.summary.moving <= 0 || s.move != null || following?.isActive == true || watch == null) return
        following = launchSafely("followMoving", onFailure = {}) {
            repeat(maxSettleReads) {
                delay(settleEveryMs)
                settle()
                if (state.value.summary.moving <= 0) return@launchSafely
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
        loading = launchSafely("refresh", onFailure = ::readFailed) { load() }
    }

    /**
     * Once a process: the choices of the last check (the ones a move uses) prefill the options and say what its copies were checked for,
     * so after a restart Choose shows them, and the confirm says what they include, instead of the first choices and a guess. A choice
     * made on the screen before this read stays.
     */
    private suspend fun seedOptions() {
        if (seeded || seeding) return
        // In flight, not done: a read that is cancelled before it answers (a newer one replaced it) leaves the next one to fill them in.
        seeding = true
        val saved = try {
            savedChoices()
        } finally {
            seeding = false
        }
        seeded = true
        if (saved == null) return
        change { it.copy(options = if (it.options == FreeUpOptions()) saved else it.options, checkedWith = it.checkedWith ?: saved) }
    }

    /** The choices the engine kept at the last check's start: the ones a move uses. Null when there are none or they cannot be read. */
    private suspend fun savedChoices(): FreeUpOptions? = try {
        engine.savedOptions()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "savedChoices: the last choices could not be read ${e.javaClass.simpleName}")
        null
    }

    /** The user picked Quick on the screen and no check was started since: only then does a Quick check start after one stopped itself. */
    private var pickedQuick = false

    /**
     * A Quick check that stopped itself put the kept choices back to the full read-back: the screen's own choice follows (it is
     * read once a process, so it would still say Quick, and the next Check or Continue would start a Quick check again), unless the
     * user picked Quick again since.
     */
    private suspend fun fullIfQuickStopped() {
        if (pickedQuick || state.value.options.method != CheckMethod.QUICK) return
        val stopped = try {
            engine.quickStopped()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fullIfQuickStopped: could not be read ${e.javaClass.simpleName}")
            false
        }
        if (stopped) backToFull()
    }

    private fun backToFull() = change { it.copy(options = it.options.copy(method = CheckMethod.FULL), checkedWith = it.checkedWith?.copy(method = CheckMethod.FULL)) }

    private suspend fun load() {
        seedOptions()
        fullIfQuickStopped()
        val options = state.value.options
        // A move of this process holds the engine and the library: the choices are not read again under it, the numbers wait for its end.
        val running = state.value.move != null
        // The Choose numbers come from the ledger and the library: the drive is asked only when they cannot be had, or on the Check tap.
        val offer = if (running) state.value.offer else engine.offer(options)
        // What only Try again can see go (a drive unplugged, a bucket offline or its list damaged) stays until it is tapped.
        val keep = state.value.refusal?.takeIf { it.keptUntilTryAgain }
        val refusal = when {
            running -> state.value.refusal
            offer == null -> engine.refusal()
            keep != null -> keep
            else -> null
        }
        val summary = engine.summary()
        val name = driveName()
        val manageNow = manage()
        change {
            // A read that was slower than a newer choice ends here: the newer read applies its own numbers, and this one's would be for
            // choices that are no longer the page's (the 30 days landing after the 90).
            if (it.options != options) return@change it
            keepResult(it, summary).copy(
                loaded = true,
                driveName = name,
                bucket = summary.destination?.isBucket ?: (refusal?.isBucket == true),
                offer = offer,
                refusal = refusal,
                couldNotRead = offer == null && refusal == null,
                summary = summary,
                manage = manageNow,
                nowMs = clock(),
            )
        }
        followMoving()
    }

    /**
     * What the journal ([summary]) lets stand of a result and of what a put back said. A result stays while the journal holds photos in
     * Trash or waiting for Android: a late Allow puts a move's photos in Trash whatever the move said, and Put them back is for those.
     * With nothing there it is over, unless it moved nothing and waits for nothing (a "no", a stop, "could not ask": the page says what
     * happened and what to do, until Done). What a put back said belongs to its result and to the journal as it was then, and to the photos
     * that were being settled then: when that count has moved on (an Allow landed), its words are the past. Read by [load] and by
     * [settleConfirm], so a result that comes back after the confirm is judged by the journal as it is now, not as it was when it was put aside.
     */
    private fun keepResult(ui: FreeUpUi, summary: FreeUpSummary): FreeUpUi {
        val result = ui.result?.takeIf { r ->
            ui.move != null || ui.moveFailed || summary.moving > 0 || summary.inTrash > 0 || (r.moved == 0 && r.end != MoveEnd.NO_ANSWER && r.waiting == 0)
        }
        val putBack = ui.putBack?.takeIf { n ->
            val sameTrash = n.inTrashAt < 0 || n.inTrashAt == summary.inTrash
            // A note that ended the result stays; one that says how many are still in Trash (a put back that changed nothing twice)
            // goes when the journal's count in Trash moves, since it would be a claim about the past.
            (n.movingAt < 0 || n.movingAt == summary.moving) &&
                (if (n.batch.isEmpty()) n.left <= 0 || sameTrash else result != null && result.batch == n.batch && sameTrash)
        }
        return ui.copy(result = result, putBack = putBack, resultInTrash = if (result == null) -1 else if (ui.resultInTrash < 0) summary.inTrash else ui.resultInTrash)
    }

    /** Every change to the state goes through here ([settleConfirm]). */
    private fun change(f: (FreeUpUi) -> FreeUpUi) {
        state.update { old -> settleConfirm(f(old)) }
    }

    /**
     * The confirm is up only while the page that shows it is the one in front (Ready, with copies to move), so a confirm hidden by a check,
     * a refusal or a result is gone, and never comes back by itself. Whatever closes it, Cancel or anything else (a backup that starts, the
     * copies that run out), the result the ask put aside ([FreeUpUi.held]) comes back, judged by the journal as it is now ([keepResult]); only
     * Move ([confirmMove]: a move runs, so nothing is brought back over it; one that ended before it asked Android for anything puts it
     * back itself, [endedBeforeAsking]) and Done ([dismiss], which clears it) let it go. So [FreeUpUi.held] is set only while the confirm is up.
     */
    private fun settleConfirm(next: FreeUpUi): FreeUpUi {
        if (next.confirming && FreeUpPages.stepOf(next) == FreeUpStep.READY && next.summary.verified > 0) return next
        if (!next.confirming && next.held == null) return next
        val closed = next.copy(confirming = false, held = null)
        val h = next.held
        if (h == null || next.result != null || next.move != null) return closed
        return keepResult(closed.copy(result = h.result, moveFailed = h.moveFailed, putBack = h.putBack, resultInTrash = h.resultInTrash), closed.summary)
    }

    private fun onCheck(c: FreeUpCheckState) {
        val before = state.value
        // Only a check seen running can have ended now: a finished one from earlier (WorkManager keeps its output) says nothing new.
        val ended = before.check.active && !c.active
        change { it.copy(check = c, starting = it.starting && !c.active) }
        // A Quick check that stopped itself: the choice on the screen is Full from here, whatever can be read of the kept ones.
        if (ended && c.quickDropped && !pickedQuick) backToFull()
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

    fun setCheckVideosInFull(inFull: Boolean) = options { it.copy(checkVideosInFull = inFull) }

    fun setCheckMethod(method: CheckMethod) {
        pickedQuick = method == CheckMethod.QUICK
        options { it.copy(method = method) }
    }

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
        change { it.copy(busy = true, notice = null, putBack = null) }
        launchSafely("check") {
            try {
                val refusal = engine.refusal()
                if (refusal != null) {
                    change { it.copy(refusal = refusal, couldNotRead = false) }
                    return@launchSafely
                }
                // Never a Quick check again after one stopped itself, unless Quick was picked again on this screen.
                fullIfQuickStopped()
                // What the check is started with is what its copies are checked for: the confirm says it (favorites, private folders).
                change { it.copy(starting = true, checkedWith = it.options) }
                engine.startCheck(state.value.options)
                pickedQuick = false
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
        launchSafely("tryAgain") {
            try {
                val refusal = engine.refusal()
                change { it.copy(refusal = refusal, couldNotRead = false) }
                if (refusal == null) loadQuietly()
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    // ---- Moving ----

    /**
     * "Move N to Trash": shows the confirm. Nothing moves yet. From a result ("Move to Trash" after a no, "Go on" after Stop, "Try again")
     * the result is put aside first ([FreeUpUi.held]), so the confirm is built by the Ready page like any other: the checked copies that
     * are left are what the confirm is about, and it comes up only for a tap, never by itself later. Cancel brings the result back.
     */
    fun askMove() {
        val s = state.value
        if (s.busy || s.move != null || s.confirming || s.summary.verified <= 0) return
        launchSafely("askMove") {
            // What the move will use is what the engine kept at the last check's start, which another window of the app may have changed
            // since this one chose: the confirm says what that includes, not this window's memory of it.
            val saved = savedChoices()
            change {
                // Not while the confirm is up already (a second tap before the choices came back): it would put the Ready page's own "no result" aside.
                if (it.busy || it.move != null || it.confirming || it.summary.verified <= 0) {
                    it
                } else {
                    // The result is put aside, not let go: Cancel gives it back with its Put them back (always overwritten, so no older one returns).
                    // A put back that ended the result leaves its note alone on the Ready page: it goes aside too.
                    val held = if (it.result != null || it.putBack != null) HeldResult(it.result, it.moveFailed, it.putBack, it.resultInTrash) else null
                    it.copy(confirming = true, result = null, moveFailed = false, choosing = false, notice = null, putBack = null, resultInTrash = -1, held = held, checkedWith = saved ?: it.checkedWith)
                }
            }
        }
    }

    /**
     * Cancel on the confirm: the result that was put aside for it comes back ([settleConfirm]), so the photos it moved keep their Put them
     * back. The journal is read first and the confirm closes with it, since a late Allow or a Restore may have changed it while the
     * confirm was up: the result that comes back is judged by that read, so its words are never the past's for a moment. The confirm is
     * still up during the read (a real hop to IO), so the page is busy meanwhile: Move to Trash starts nothing and a second Cancel is
     * ignored, as when the confirm is closed already.
     */
    fun cancelMove() {
        val s = state.value
        if (s.held == null) {
            change { it.copy(confirming = false) }
            return
        }
        if (s.busy) return
        change { it.copy(busy = true) }
        launchSafely("cancelMove", onFailure = { change { it.copy(confirming = false, busy = false) } }) {
            val summary = summaryOrNull()
            change { it.copy(confirming = false, busy = false, summary = summary ?: it.summary) }
            refresh()
        }
    }

    /**
     * A move that ended before it asked Android for anything (refused at its start: the drive gone, a backup running, nothing to move):
     * no batch was made, so nothing of it is in Trash or waiting. The engine makes the batch's id only after those early returns.
     */
    private fun endedBeforeAsking(r: MoveResult) = r.batch.isEmpty() && r.moved == 0 && r.waiting == 0 && r.landedEarlier == 0

    /** The confirm's "Move to Trash". Does nothing unless the confirm is up, and nothing while a move runs. */
    fun confirmMove() {
        val s = state.value
        if (!s.confirming || s.move != null || s.busy) return
        // What the ask put aside is kept until the move returns: a move refused at its start did nothing, and its answer must not cost the
        // earlier move's photos in Trash their Put them back.
        val held = s.held
        stopMove.set(false)
        change { it.copy(confirming = false, move = MoveRun(0, s.summary.verified), result = null, moveFailed = false, choosing = false, notice = null, putBack = null, resultInTrash = -1) }
        scope.launch {
            try {
                var failed = false
                val ended = try {
                    // Only what this confirm counted: one checked since it was built stays (its words were not about it).
                    engine.move(forwarding, s.summary.verifiedIds, stop = { stopMove.get() }, progress = { p -> change { it.copy(move = it.move?.copy(moved = p.moved, total = p.total)) } })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Whatever happened, the journal and MediaStore know: what is in Trash now is read, not assumed to be nothing.
                    Log.w(TAG, "confirmMove: the move failed ${e.javaClass.simpleName}")
                    failed = true
                    null
                }
                // The journal as the move left it is read first, so the result and the figures it is read against arrive in one change.
                // A move that threw has no counts: what is in Trash is for the page to say from the journal as it is at each read.
                val summary = summaryOrNull()
                val result = ended ?: MoveResult(MoveEnd.NO_ANSWER)
                if (held != null && !failed && endedBeforeAsking(result)) {
                    // The held result comes back through [settleConfirm], judged by the journal just read; the refusal is said as a notice.
                    val ending = (if (state.value.bucket) BucketText.moveEnded(result) else null)
                        ?: FreeUpText.moveEnded(result, state.value.driveName, (summary ?: state.value.summary).verifiedUntilMs) ?: FreeUpText.nothingMoved()
                    change { it.copy(move = null, held = held, notice = ending, summary = summary ?: it.summary) }
                } else {
                    change { it.copy(move = null, result = result, moveFailed = failed, summary = summary ?: it.summary, resultInTrash = summary?.inTrash ?: -1) }
                }
            } finally {
                // Whatever ended the run (an Error as well), the page is never left on "Moving" with Back blocked, or on the counts from
                // before the move: the journal is read again.
                change { it.copy(move = null) }
                loadQuietly()
            }
        }
    }

    /** What the shell's requests have shown or could not show so far: it moves when a tap sent a request, answered or not. */
    private fun requestsSent(): Int = forwarding.answered + forwarding.unasked

    private suspend fun summaryOrNull(): FreeUpSummary? = try {
        engine.summary()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "summary: failed ${e.javaClass.simpleName}")
        null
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
        // Taken now: the read after the put back may let the result go (nothing left in Trash) before the note is made.
        val changedPhotos = s.result?.changed ?: 0
        // Not while the last tap left nothing to do until the journal changes (the button looks it): each tap after that needs a change.
        if (batch.isEmpty() || s.busy || s.move != null || s.putBack?.takeIf { it.batch == batch }?.waits == true) return
        // An earlier tap's line (Look again's: "Their copies are in your bucket.") is not about what this puts back.
        change { it.copy(busy = true, notice = null) }
        launchSafely("putBack") {
            try {
                val sent = requestsSent()
                val r = engine.putBack(forwarding, batch)
                val asked = requestsSent() != sent
                // The journal as this put back left it, read once: the page and the note both go by that read. A note made from an earlier
                // read than the page's is dropped at once when an Allow landed between the two, and the page then claims nothing was said.
                loadQuietly()
                change { old ->
                    val moving = old.summary.moving
                    val unsettled = moving > 0
                    // A busy engine says nothing of the items: the last count it gave (and the journal it was about) is kept.
                    val before = old.putBack?.takeIf { it.batch == batch }
                    // Tied to the photos being settled only when the words say so: it goes when that count moves on.
                    val movingAt = if (unsettled) moving else -1
                    // The same answer again (back, left, photos being settled) and no request went out for either tap: a photo whose Trash
                    // row cannot be read stays in Trash, and a full disk puts nothing in the journal, however often this is tapped. A declined
                    // Restore or a dialog that could not open sent a request, and the next tap may raise a working one: never the same answer
                    // (the note of a tap that sent a request has no back count, so no tap after it equals it).
                    val stalled = !r.busy && !asked && before != null && before.back == r.back && before.left == r.stillInTrash && before.movingAt == movingAt
                    // Some still in Trash, or photos being settled (the last batch of a move that ended with no room or got no answer, or
                    // another move's): the result stays, so what settles into Trash has its button, and a second tap puts back the rest.
                    val more = r.busy || (r.stillInTrash > 0 && !stalled) || unsettled
                    // With nothing to put back now and the same answer to get, only a change in the journal gives a tap anything to do.
                    val waits = unsettled && (stalled || (r.back == 0 && r.stillInTrash == 0))
                    // A put back that ends the result takes its warning for changed photos with it: the note says it again.
                    val changed = if (more) 0 else changedPhotos
                    val text = FreeUpText.putBackDone(r, unsettled = unsettled, stalled = stalled, waits = waits, drive = old.driveName, changed = changed, bucket = old.bucket)
                    val note = if (r.busy) {
                        (before ?: PutBackNote(text, batch, 0, 0, inTrashAt = old.summary.inTrash)).copy(text = text)
                    } else {
                        PutBackNote(text, if (more) batch else "", r.stillInTrash, r.gone, old.summary.inTrash, if (asked) -1 else r.back, movingAt, waits, changed)
                    }
                    old.copy(result = if (more) old.result else null, choosing = if (more) old.choosing else false, putBack = note)
                }
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    /**
     * "Put them back" for the photos in Trash whose copy was gone from the bucket after their move ([FreeUpSummary.goneBatches]): exactly
     * those leave Trash again, through the engine, and the page says how many are back.
     */
    fun putBackGone() {
        val s = state.value
        val batches = s.summary.goneBatches
        if (batches.isEmpty() || s.busy || s.move != null) return
        change { it.copy(busy = true, notice = null) }
        launchSafely("putBackGone") {
            try {
                var back = 0
                var left = 0
                var busy = false
                for (batch in batches) {
                    val r = engine.putBack(forwarding, batch)
                    back += r.back
                    left += r.stillInTrash
                    busy = busy || r.busy
                }
                loadQuietly()
                change { it.copy(notice = BucketText.goneBack(back, left, busy)) }
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    /** "Put them back" for the photos in Trash whose copy has not been looked at since their move: exactly those leave Trash. */
    fun putBackUnlooked() {
        val s = state.value
        if (s.summary.notLookedAfter <= 0 || s.busy || s.move != null) return
        change { it.copy(busy = true, notice = null) }
        launchSafely("putBackUnlooked") {
            try {
                val r = engine.putBackNotLooked(forwarding)
                loadQuietly()
                change { it.copy(notice = BucketText.goneBack(r.back, r.stillInTrash, r.busy)) }
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    /** "Look again": the photos in Trash whose copy could not be looked at after their move, looked at now; the journal says what came of it. */
    fun lookAgain() {
        val s = state.value
        // Not during a check: its session holds the bucket, and "could not be looked at now" would blame the network.
        if (s.summary.notLookedAfter <= 0 || s.busy || s.move != null || s.check.active) return
        change { it.copy(busy = true, notice = null) }
        launchSafely("lookAgain") {
            try {
                val looked = engine.lookAfterMoves()
                loadQuietly()
                change { it.copy(notice = BucketText.lookedAgain(looked)) }
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    /**
     * The answer of Android's permission dialog for photo locations (asked from "Allow photo locations"). Granted: ask the engine again,
     * and let go of a result that ended because the access was gone, unless it holds photos in Trash (then it stays, with Put them back,
     * until Done). Not granted: the next button is the phone's settings page.
     */
    fun locationAnswered(granted: Boolean) {
        change { it.copy(locationAsked = !granted, result = it.result?.takeUnless { r -> granted && r.end == MoveEnd.LOCATION_ACCESS_LOST && r.moved == 0 && r.waiting == 0 }) }
        tryAgain()
    }

    fun backUpAgain() {
        if (state.value.busy) return
        change { it.copy(busy = true) }
        launchSafely("backUpAgain") {
            try {
                val n = engine.backUpAgain()
                change { it.copy(notice = FreeUpText.backingUpAgain(n)) }
                loadQuietly()
            } finally {
                change { it.copy(busy = false) }
            }
        }
    }

    fun chooseAgain() = change { it.copy(choosing = true) }

    fun seeChecked() = change { it.copy(choosing = false) }

    /** "Done" on the result. */
    fun dismiss() = change { it.copy(result = null, moveFailed = false, choosing = false, notice = null, putBack = null, resultInTrash = -1, confirming = false, held = null) }

    /** The copies that did not match, or null when the journal could not be read (the sheet says so; no read ends the app). */
    suspend fun noMatches(): List<FreeUpRecord>? = readList("noMatches") { engine.noMatches() }

    /** What Free up space freed, or null when the journal could not be read (Freed up says so; no read ends the app). */
    suspend fun freed(): List<FreeUpRecord>? = readList("freed") { engine.freed() }

    private suspend fun readList(what: String, read: suspend () -> List<FreeUpRecord>): List<FreeUpRecord>? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$what: failed ${e.javaClass.simpleName}")
        null
    }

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
            FreeUpAction.PUT_BACK_GONE -> putBackGone()
            FreeUpAction.LOOK_AGAIN -> lookAgain()
            FreeUpAction.PUT_BACK_UNLOOKED -> putBackUnlooked()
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

/** A list read from the engine: [rows] null when the journal could not be read (the screen says "Could not read"), whereas no [ListRead] yet is still reading. */
internal class ListRead(val rows: List<FreeUpRecord>?)
