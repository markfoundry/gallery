package com.markfoundry.gallery.ui.viewer.lift

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.CutoutFailure
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.LiftBackend
import com.markfoundry.gallery.ml.cutout.LiftOutcome
import com.markfoundry.gallery.ml.cutout.PixelSource
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.ml.cutout.SubjectKey
import com.markfoundry.gallery.ml.cutout.SubjectLifter
import com.markfoundry.gallery.ml.cutout.SubjectPicker
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A photo as the lift knew it when it started on it: what a later look at the library is compared with. A photo that was trashed,
 * moved to another folder, rotated or edited since has another stamp (the folder fields are what the cover rule reads; [version] is
 * the app's own count of writes to the file, which also moves when a Rotate leaves the size as it was).
 */
internal data class LiftStamp(
    val id: Long,
    val modifiedSec: Long,
    val sizeBytes: Long,
    val bucket: String,
    val relativePath: String,
    val expiresSec: Long,
    val version: Long,
) {
    companion object {
        fun of(item: MediaItem, version: Long) = LiftStamp(item.id, item.modifiedSec, item.sizeBytes, item.bucket, item.relativePath, item.expiresSec, version)
    }
}

/** Where the lift is: nothing, the model is working on a press, or a subject is lifted. */
internal sealed interface LiftPhase<out A> {
    data object Idle : LiftPhase<Nothing>

    /** A press at ([u], [v]) (fractions of the photo) is being worked on. */
    class Working(val item: MediaItem, val stamp: LiftStamp, val u: Float, val v: Float) : LiftPhase<Nothing>

    /** [press] is a point on the lifted part (the one the finger gave, or one made from the part for a screen reader's "Lift subject"). */
    class Lifted<A>(val item: MediaItem, val stamp: LiftStamp, val art: A, val result: CutoutResult, val press: PressPoint?) : LiftPhase<A>
}

/** What the action row is making right now (one at a time). */
internal enum class LiftJob { COPY, SHARE, SAVE }

/** The decoded preview of the photo the finger is on, kept from the early step to the press that follows it. One photo at a time, found by its stamp. */
internal class PreviewSlot<P> {
    private var key: LiftStamp? = null
    private var value: P? = null

    @Synchronized
    fun put(key: LiftStamp, value: P) {
        this.key = key
        this.value = value
    }

    @Synchronized
    fun take(key: LiftStamp): P? = value.takeIf { this.key == key }.also { if (it != null) clear() }

    @Synchronized
    fun holds(): Boolean = value != null

    @Synchronized
    fun clear() {
        key = null
        value = null
    }
}

/** Everything [LiftFlow] needs from the phone, so its rules run on the JVM with fakes. */
internal interface LiftHost<P : PixelSource, A : Any> {
    /** The photo as the library has it now; null when it is gone from it (trashed, moved to the Vault, deleted). */
    fun live(id: Long): MediaItem?

    fun stamp(item: MediaItem): LiftStamp

    /** The page of [item] is covered right now (a blurred folder). Reads the item's folder: pass the library's current item. */
    fun covers(item: MediaItem): Boolean

    fun supports(item: MediaItem): Boolean

    /** Where the model file stands; null until the first answer. */
    fun model(): ModelUi?

    /** The pager is at rest on this page: nothing is being swiped. */
    fun settled(): Boolean

    val ask: LiftAskPolicy

    /** Raises the model's consent sheet (or starts the download when the person allowed it); [onNotNow] runs on "Not now". */
    fun askModel(onNotNow: () -> Unit)

    fun buzz(buzz: LiftBuzz)

    fun backend(item: MediaItem, slot: PreviewSlot<P>, stamp: LiftStamp): LiftBackend<P>

    /** The lift's pictures for [result] on [preview]; null when there is nothing to draw. */
    fun buildArt(preview: P, result: CutoutResult, cancelled: () -> Boolean): A?

    /** Drops everything the model kept for [item]. */
    fun forget(item: MediaItem)

    /** The key the model's answers for [item] are kept under (the library's current item). */
    fun cacheKey(item: MediaItem): SubjectKey

    /** The keys the model has answers kept under now. */
    fun cachedKeys(): List<SubjectKey>

    /** Drops every answer the model kept whose key [keep] refuses. */
    fun retainCached(keep: (SubjectKey) -> Boolean)

    /** The app wrote to [item]'s file in place (a Rotate): its write count moves, and the pictures made of the old file go. */
    fun replaced(item: MediaItem)

    /** The lift comes in (from nothing), and goes out; [reset] puts it back to nothing at once. */
    suspend fun appear()

    suspend fun leave()

    fun reset()

    /** The PNG of [result] for [item], at the size a file needs (blocking). */
    fun write(item: MediaItem, result: CutoutResult, cancelled: () -> Boolean): File

    /** Deletes a file [write] made that was never handed over (and the folder it was made in). */
    fun discard(file: File)

    /** Hands [file] over (clipboard, share sheet or library); true when it was done. */
    suspend fun deliver(job: LiftJob, item: MediaItem, file: File): Boolean

    /** An action failed with [t]: say so. */
    fun failed(job: LiftJob, item: MediaItem, t: Throwable)

    /** Open the Cut out screen for [item] with [press] picked. */
    fun edit(item: MediaItem, press: PressPoint?)
}

/**
 * Press and hold on a still photo lifts the subject under the finger (docs/CUTOUT.md): the state of one viewer's lift, and the rules
 * that keep it honest. What is lifted, the work behind it and the actions all hold the photo's [LiftStamp] and are dropped the moment
 * the library no longer has that photo as it was (trashed, moved, rotated, edited) or the page is covered. Pure Kotlin but for
 * Compose's state holders: the phone is behind [LiftHost], and the steps of the model are [SubjectLifter]'s.
 *
 * Work is cancelled by a flag the steps look at between them. A run of the model itself (ONNX Runtime) cannot be interrupted: a
 * cancelled run ends when the run does, and what it found is thrown away.
 */
internal class LiftFlow<P : PixelSource, A : Any>(
    private val scope: CoroutineScope,
    /** Where the model and the drawing run. */
    private val work: CoroutineDispatcher,
    /** Where files are written. */
    private val io: CoroutineDispatcher,
    private val host: LiftHost<P, A>,
) {
    var phase: LiftPhase<A> by mutableStateOf(LiftPhase.Idle)
        private set

    /** The lift is on its way out (its row is already gone). */
    var leaving: Boolean by mutableStateOf(false)
        private set

    var working: LiftJob? by mutableStateOf(null)
        private set

    private class Held(val item: MediaItem, val stamp: LiftStamp)

    private class Kept<A>(val held: Held, val result: CutoutResult, val art: A)

    /** The file of the last Copy, Share or Save and whether it was handed over (a handed-over file is the other app's to read: it stays). */
    private class Made(val result: CutoutResult, val file: File) {
        @Volatile
        var delivered = false
    }

    private val slot = PreviewSlot<P>()
    private var job: Job? = null
    private var warmJob: Job? = null
    private var actionJob: Job? = null

    /** A stopped job whose run of the model is still going (ONNX Runtime cannot be interrupted): the next run waits for it. */
    private var draining: Job? = null

    // Compose state, so the watcher sees what the lift holds change.
    private var warming: Held? by mutableStateOf(null)

    /** The pictures of the last lift, so the same subject again only has to be drawn. One entry. */
    private var kept: Kept<A>? by mutableStateOf(null)

    @Volatile
    private var made: Made? = null

    /** Moves when the model's cache was swept, so the watcher looks again (what it read of the cache is not Compose state). */
    private var swept by mutableIntStateOf(0)

    val active: Boolean get() = phase !is LiftPhase.Idle

    /** The photo being worked on or lifted, or null. */
    val item: MediaItem? get() = held(phase)?.item

    fun isActive(itemId: Long): Boolean = item?.id == itemId

    private fun held(p: LiftPhase<A>): Held? = when (p) {
        is LiftPhase.Working -> Held(p.item, p.stamp)
        is LiftPhase.Lifted -> Held(p.item, p.stamp)
        LiftPhase.Idle -> null
    }

    /** What the lift holds something for: the photo lifted or being worked on, the one being warmed up, and the one its pictures are kept for. */
    private fun holds(): List<Held> = listOfNotNull(held(phase), warming, kept?.held)

    /** Not the photo it was, or covered: nothing may be read of it, run on it or written of it. Reads Compose state; safe to ask from any thread. */
    private fun unusable(item: MediaItem, stamp: LiftStamp): Boolean {
        val live = host.live(item.id) ?: return true
        return host.stamp(live) != stamp || host.covers(live)
    }

    /** The model may keep an answer under [key]: the photo is in the library, not covered, and as the key says (not written to since). Any thread. */
    fun mayKeep(key: SubjectKey): Boolean {
        val live = host.live(key.id) ?: return false
        return !host.covers(live) && host.cacheKey(live) == key
    }

    /** Something the lift holds, or the model's cache keeps an answer for, has been covered, trashed, moved or changed: [dropLost] has work to do. */
    fun needsDrop(): Boolean =
        // The sweep count is read first on purpose: it moves after every sweep, so the watcher looks again even when nothing else changed.
        swept >= 0 && (holds().any { unusable(it.item, it.stamp) } || host.cachedKeys().any { !mayKeep(it) })

    /** Lets go of everything held for a photo that is covered, gone or changed, and of every answer the model kept for one. */
    fun dropLost() {
        holds().filter { unusable(it.item, it.stamp) }.map { it.item }.distinctBy { it.id }.forEach { lose(it) }
        host.retainCached(::mayKeep)
        swept++
    }

    /**
     * The photo is about to be written to (Trash, the Vault, a move, a Rotate): from this moment nothing of it is read, kept or
     * written. The library takes a while to show the change, so the watcher would be late; this is at the action's start.
     */
    fun photoChanging(item: MediaItem) = lose(item)

    /** [item]'s file was replaced in place (a Rotate kept its size, its date may be the same second): the write count moves, and the lift of the old file goes. */
    fun fileReplaced(item: MediaItem) {
        host.replaced(item)
        lose(item)
    }

    /** [item]'s page was covered, or the photo changed or left: its work stops, nothing of it is kept, and the lift is gone at once. */
    private fun lose(item: MediaItem) {
        stopWarm()
        slot.clear()
        host.forget(item)
        if (kept?.held?.item?.id == item.id) kept = null
        discardMade()
        if (isActive(item.id)) dismiss(immediate = true)
    }

    /** Stops the early step; its run of the model, if it is in one, is waited for by the next run ([draining]). */
    private fun stopWarm() {
        warmJob?.let { stop(it) }
        warmJob = null
        warming = null
    }

    private fun stop(job: Job) {
        job.cancel()
        if (!job.isCompleted) draining = job
    }

    /** The file of the last action, when it was never handed over: nobody else can be reading it. */
    private fun discardMade() {
        val m = made ?: return
        made = null
        if (!m.delivered) host.discard(m.file)
    }

    private fun situation(live: MediaItem) = LiftSituation(host.supports(live), host.covers(live), host.model(), host.ask.declined)

    /** Reads the photo and asks the model for the whole picture ahead of the press, so the press itself only has to cut the subject out. Nothing for a photo the press would not lift, or while the pager is moving. */
    fun warm(item: MediaItem) {
        if (active || warmJob?.isActive == true || draining?.isCompleted == false || !host.settled()) return
        val live = host.live(item.id) ?: return
        if (LiftGate.decide(situation(live)) != LiftVerdict.RUN) return
        val stamp = host.stamp(live)
        val lifter = SubjectLifter({ unusable(live, stamp) }, host.backend(live, slot, stamp))
        warming = Held(live, stamp)
        warmJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                withContext(work) { lifter.warm({ self?.isActive != true }) { slot.put(stamp, it) } }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "warm: failed", t)
            } finally {
                if (warming?.stamp == stamp) warming = null
            }
        }
    }

    /** The finger moved or lifted before the press: the early work is dropped. */
    fun cancelWarm() {
        stopWarm()
        if (!active) slot.clear()
    }

    /**
     * A press and hold at ([u], [v]) of the photo; [press] is the same with how near a subject must be (null: the biggest, what the
     * screen reader's action asks for). True when the press was taken (the gesture then keeps the finger's release from being a tap).
     */
    fun press(item: MediaItem, press: PressPoint?, u: Float, v: Float): Boolean {
        if (active) return false
        val live = host.live(item.id) ?: return false
        when (LiftGate.decide(situation(live))) {
            LiftVerdict.IGNORE -> return false
            LiftVerdict.ASK_MODEL -> {
                host.buzz(LiftFeel.buzz(LiftEvent.PRESSED))
                host.askModel { host.ask.noteDeclined() }
                return true
            }
            LiftVerdict.RUN -> Unit
        }
        val stamp = host.stamp(live)
        host.buzz(LiftFeel.buzz(LiftEvent.PRESSED))
        val lifter = SubjectLifter({ unusable(live, stamp) }, host.backend(live, slot, stamp))
        leaving = false
        val started = System.nanoTime()
        // The same subject again: the model's answer and the pictures made from it are kept (the answer is the cache's, by the photo's stamp), so it only has to be drawn.
        val again = lifter.cached(press)
        val old = kept
        if (again != null && old != null && old.result === again.result) {
            phase = LiftPhase.Lifted(live, stamp, old.art, again.result, press ?: SubjectPicker.anchor(again.result.labeling, again.label))
            host.buzz(LiftFeel.buzz(LiftEvent.LIFTED))
            Log.i(TAG, "press: id=${live.id} lifted again in ${(System.nanoTime() - started) / 1_000_000} ms")
            job = scope.launch { host.appear() }
            return true
        }
        phase = LiftPhase.Working(live, stamp, u, v)
        job = scope.launch {
            val self = currentCoroutineContext()[Job]
            val cancelled = { self?.isActive != true }
            try {
                (warmJob ?: draining)?.join()
                val outcome = withContext(work) { lifter.lift(press, cancelled) }
                val art = (outcome as? LiftOutcome.Lifted)?.let { l -> withContext(work) { host.buildArt(l.preview, l.result, cancelled) } }
                when {
                    outcome === LiftOutcome.Covered || unusable(live, stamp) -> {
                        lose(live)
                        phase = LiftPhase.Idle
                    }
                    outcome is LiftOutcome.Lifted && art != null -> {
                        kept = Kept(Held(live, stamp), outcome.result, art)
                        phase = LiftPhase.Lifted(live, stamp, art, outcome.result, press ?: SubjectPicker.anchor(outcome.result.labeling, outcome.label))
                        host.buzz(LiftFeel.buzz(LiftEvent.LIFTED))
                        Log.i(TAG, "press: id=${live.id} lifted in ${(System.nanoTime() - started) / 1_000_000} ms")
                        host.appear()
                    }
                    else -> {
                        host.buzz(LiftFeel.buzz(LiftEvent.NO_SUBJECT))
                        phase = LiftPhase.Idle
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "press: id=${live.id} failed (${CutoutFailure.of(t)})", t)
                host.buzz(LiftFeel.buzz(LiftEvent.COULD_NOT))
                phase = LiftPhase.Idle
            }
        }
        return true
    }

    /** What a screen reader's "Lift subject" does: the biggest subject, with the ring in the middle. */
    fun liftMain(item: MediaItem): Boolean = press(item, null, 0.5f, 0.5f)

    /**
     * Puts the lift away: a tap outside, Back, a swipe or a pinch, the page changing, the sheet opening. Everything running stops
     * (the early step too). The pictures of the last lift stay for the same subject again; they go with [lose] and [release].
     * [immediate]: no fade (the page was covered).
     */
    fun dismiss(immediate: Boolean = false) {
        job?.let { stop(it) }
        job = null
        stopWarm()
        actionJob?.cancel()
        actionJob = null
        working = null
        slot.clear()
        val p = phase
        if (p is LiftPhase.Lifted && !immediate) {
            leaving = true
            scope.launch {
                host.leave()
                if (phase === p) clear()
            }
        } else {
            clear()
        }
    }

    private fun clear() {
        phase = LiftPhase.Idle
        leaving = false
        discardMade()
        host.reset()
    }

    /** Frees what is held (the viewer closing; the viewer also empties the model's cache). */
    fun release() {
        job?.cancel()
        warmJob?.cancel()
        actionJob?.cancel()
        warming = null
        slot.clear()
        discardMade()
        kept = null
        phase = LiftPhase.Idle
    }

    /** The phone is short of memory: the kept pictures go (the next lift of the same subject draws them again). */
    fun trim() {
        kept = null
    }

    fun copy() = make(LiftJob.COPY)

    fun share() = make(LiftJob.SHARE)

    fun save() = make(LiftJob.SAVE)

    /** Opens the Cut out screen on the same photo with the same subject. */
    fun edit() {
        val p = phase as? LiftPhase.Lifted ?: return
        if (unusable(p.item, p.stamp)) {
            lose(p.item)
            return
        }
        host.edit(host.live(p.item.id) ?: return, p.press)
        dismiss(immediate = true)
    }

    private fun make(which: LiftJob) {
        val p = phase as? LiftPhase.Lifted ?: return
        if (working != null || leaving) return
        // The photo the lift was made on may be another by now (moved to a blurred folder, trashed, rotated): nothing is read or written then.
        if (unusable(p.item, p.stamp)) {
            lose(p.item)
            return
        }
        working = which
        actionJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                // The same PNG as the Cut out screen makes for this subject: made at the size the file needs, once per lift.
                val m = made?.takeIf { it.result === p.result && it.file.isFile }
                    ?: withContext(io) {
                        // The block ends with the file known to [made] (a withContext that is cancelled meanwhile throws on its way out, after the
                        // block: a file noted only after it would be left behind), and gone at once when the job was stopped meanwhile. Until it
                        // is handed over, a lift that is put away takes the file with it.
                        discardMade()
                        val fresh = Made(p.result, host.write(p.item, p.result, { self?.isActive != true }))
                        made = fresh
                        if (self?.isActive != true) discardMade()
                        fresh
                    }.takeIf { made === it }
                if (m == null || unusable(p.item, p.stamp)) {
                    // Covered or changed while the file was being made (or before it is handed over): it goes unused.
                    lose(p.item)
                    return@launch
                }
                m.delivered = true
                val ok = host.deliver(which, p.item, m.file)
                if (!ok) m.delivered = false
                host.buzz(if (ok) LiftBuzz.LIFTED else LiftBuzz.NOTHING_THERE)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "make: $which failed for id=${p.item.id}", t)
                host.failed(which, p.item, t)
                host.buzz(LiftBuzz.NOTHING_THERE)
            } finally {
                working = null
            }
        }
    }

    private companion object {
        const val TAG = "SubjectLift"
    }
}
