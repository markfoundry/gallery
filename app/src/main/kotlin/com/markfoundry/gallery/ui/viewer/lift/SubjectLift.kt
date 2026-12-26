package com.markfoundry.gallery.ui.viewer.lift

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CopyNote
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.BitmapPixelSource
import com.markfoundry.gallery.ml.cutout.CutoutFailure
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.CutoutRunner
import com.markfoundry.gallery.ml.cutout.LiftBackend
import com.markfoundry.gallery.ml.cutout.LiftOutcome
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.ml.cutout.SubjectLifter
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.models.rememberModelDownloads
import com.markfoundry.gallery.ui.models.rememberModelUi
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.viewer.cutout.CutoutExport
import com.markfoundry.gallery.ui.viewer.cutout.CutoutOutputs
import com.markfoundry.gallery.ui.viewer.cutout.CutoutText
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the lift is: nothing, the model is working on a press, or a subject is lifted. */
internal sealed interface LiftPhase {
    data object Idle : LiftPhase

    /** A press at ([u], [v]) (fractions of the photo) is being worked on. */
    class Working(val item: MediaItem, val u: Float, val v: Float) : LiftPhase

    class Lifted(val item: MediaItem, val art: LiftArt, val result: CutoutResult, val press: PressPoint?) : LiftPhase
}

/** What the action row is making right now (one at a time). */
internal enum class LiftJob { COPY, SHARE, SAVE }

/** The decoded preview of the photo the finger is on, kept from the early step to the press that follows it. One photo at a time. */
internal class PreviewSlot {
    private var key: Long? = null
    private var bitmap: Bitmap? = null

    @Synchronized
    fun put(id: Long, bitmap: Bitmap) {
        key = id
        this.bitmap = bitmap
    }

    @Synchronized
    fun take(id: Long): Bitmap? = bitmap.takeIf { key == id }.also { if (it != null) clear() }

    @Synchronized
    fun clear() {
        key = null
        bitmap = null
    }
}

/** The lift's reading of the photo and its model, on the phone: the preview from the slot or the decoder, the answers through the shared cache. */
internal class AndroidLiftBackend(private val context: Context, private val item: MediaItem, private val slot: PreviewSlot) : LiftBackend<BitmapPixelSource> {
    override fun decode() = BitmapPixelSource(slot.take(item.id) ?: CutoutRunner.decodePreview(context, item))

    override fun hasPass1() = CutoutRunner.hasPass1(item)

    override fun matte(preview: BitmapPixelSource, cancelled: () -> Boolean) = CutoutRunner.computePass1(context, item, preview.bitmap, cancelled)

    override fun keepPass1(pass1: CutoutResult) = CutoutRunner.keepPass1(item, pass1)

    override fun choose(pass1: CutoutResult, press: PressPoint?) = CutoutRunner.choose(pass1, press)

    override fun subject(pass1: CutoutResult, label: Int, preview: BitmapPixelSource, cancelled: () -> Boolean) =
        CutoutRunner.computeSubject(context, item, pass1, label, preview.bitmap, cancelled)

    override fun keepSubject(label: Int, cut: CutoutResult) = CutoutRunner.keepSubject(item, label, cut)
}

/** The one remembered bit of the lift, in the app's private hints file (the scroller's hint lives there too): no new store. */
internal class PrefsLiftAskStore(context: Context) : LiftAskStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override var declined: Boolean
        get() = prefs.getBoolean(KEY, false)
        set(value) = prefs.edit().putBoolean(KEY, value).apply()

    private companion object {
        const val FILE = "grid_hints"
        const val KEY = "liftAskDeclined"
    }
}

/**
 * Press and hold on a still photo lifts the subject under the finger (docs/CUTOUT.md): the rest dims, the subject rises with a soft
 * shadow and an outline, and a small row offers Copy, Share, Save and Edit for that subject only. This holds the state of one viewer:
 * what is lifted, the work behind it, and the actions. The gesture is in [SubjectLiftOverlay]; the decisions are the pure ones of
 * `LiftPolicy.kt`; the order of the steps is [SubjectLifter].
 */
@Stable
internal class SubjectLift(
    private val context: Context,
    private val scope: CoroutineScope,
    private val buzz: (LiftBuzz) -> Unit,
    private val ask: LiftAskPolicy,
    /** The page is covered right now (read again at every step: leaving the app covers a page while the work runs). */
    private val covers: (MediaItem) -> Boolean,
    private val modelUi: () -> ModelUi?,
    /** Raises the model's consent sheet (or starts the download when the person allowed it); the lambda runs on "Not now". */
    private val askModel: (onNotNow: () -> Unit) -> Unit,
    private val outputs: (MediaItem) -> CutoutOutputs,
    private val edit: (MediaItem, PressPoint?) -> Unit,
    private val motion: () -> MotionTokens,
    private val sdk: Int = Build.VERSION.SDK_INT,
) {
    var phase: LiftPhase by mutableStateOf(LiftPhase.Idle)
        private set

    /** 0 to 1: how far the lift has come (the dim, the rise, the shadow and the outline follow it). Read at draw time. */
    val progress = Animatable(0f)

    /** The lift is on its way out (its row is already gone). */
    var leaving: Boolean by mutableStateOf(false)
        private set

    var working: LiftJob? by mutableStateOf(null)
        private set

    private val slot = PreviewSlot()
    private var job: Job? = null
    private var warmJob: Job? = null
    private var actionJob: Job? = null
    private var made: Pair<CutoutResult, File>? = null

    val active: Boolean get() = phase !is LiftPhase.Idle

    /** The photo being worked on or lifted, or null. */
    val item: MediaItem? get() = when (val p = phase) {
        is LiftPhase.Working -> p.item
        is LiftPhase.Lifted -> p.item
        LiftPhase.Idle -> null
    }

    fun isActive(itemId: Long): Boolean = when (val p = phase) {
        is LiftPhase.Working -> p.item.id == itemId
        is LiftPhase.Lifted -> p.item.id == itemId
        LiftPhase.Idle -> false
    }

    fun supports(item: MediaItem): Boolean = LiftGate.supported(item, sdk)

    private fun situation(item: MediaItem) = LiftSituation(supports(item), covers(item), modelUi(), ask.declined)

    /** Reads the photo and asks the model for the whole picture ahead of the press, so the press itself only has to cut the subject out. Nothing for a photo the press would not lift. */
    fun warm(item: MediaItem) {
        if (active || warmJob?.isActive == true || LiftGate.decide(situation(item)) != LiftVerdict.RUN) return
        val lifter = SubjectLifter({ covers(item) }, AndroidLiftBackend(context, item, slot))
        warmJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                withContext(Dispatchers.Default) { lifter.warm({ self?.isActive != true }) { slot.put(item.id, it.bitmap) } }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "warm: failed", t)
            }
        }
    }

    /** The finger moved or lifted before the press: the early work is dropped. */
    fun cancelWarm() {
        warmJob?.cancel()
        warmJob = null
        if (!active) slot.clear()
    }

    /**
     * A press and hold at ([u], [v]) of the photo; [press] is the same with how near a subject must be (null: the biggest, what the
     * screen reader's action asks for). True when the press was taken (the gesture then keeps the finger's release from being a tap).
     */
    fun press(item: MediaItem, press: PressPoint?, u: Float, v: Float): Boolean {
        if (active) return false
        when (LiftGate.decide(situation(item))) {
            LiftVerdict.IGNORE -> return false
            LiftVerdict.ASK_MODEL -> {
                buzz(LiftFeel.buzz(LiftEvent.PRESSED))
                askModel { ask.noteDeclined() }
                return true
            }
            LiftVerdict.RUN -> Unit
        }
        buzz(LiftFeel.buzz(LiftEvent.PRESSED))
        val lifter = SubjectLifter({ covers(item) }, AndroidLiftBackend(context, item, slot))
        phase = LiftPhase.Working(item, u, v)
        leaving = false
        job = scope.launch {
            val self = currentCoroutineContext()[Job]
            val cancelled = { self?.isActive != true }
            val started = SystemClock.elapsedRealtime()
            try {
                warmJob?.join()
                val outcome = withContext(Dispatchers.Default) { lifter.lift(press, cancelled) }
                val art = (outcome as? LiftOutcome.Lifted)?.let { l -> withContext(Dispatchers.Default) { LiftArtBuilder.build(l.preview, l.result, cancelled) } }
                when {
                    outcome === LiftOutcome.Covered || covers(item) -> phase = LiftPhase.Idle
                    outcome is LiftOutcome.Lifted && art != null -> {
                        phase = LiftPhase.Lifted(item, art, outcome.result, press)
                        buzz(LiftFeel.buzz(LiftEvent.LIFTED))
                        Log.i(TAG, "press: id=${item.id} lifted in ${SystemClock.elapsedRealtime() - started} ms")
                        progress.snapTo(0f)
                        progress.animateTo(1f, motion().spatial())
                    }
                    else -> {
                        buzz(LiftFeel.buzz(LiftEvent.NO_SUBJECT))
                        phase = LiftPhase.Idle
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "press: id=${item.id} failed (${CutoutFailure.of(t)})", t)
                buzz(LiftFeel.buzz(LiftEvent.COULD_NOT))
                phase = LiftPhase.Idle
            }
        }
        return true
    }

    /** What a screen reader's "Lift subject" does: the biggest subject, with the ring in the middle. */
    fun liftMain(item: MediaItem): Boolean = press(item, null, 0.5f, 0.5f)

    /** Puts everything back: a tap outside, Back, a swipe or a pinch, the page changing, the sheet opening. [immediate]: no fade (the page was covered). */
    fun dismiss(immediate: Boolean = false) {
        job?.cancel()
        job = null
        actionJob?.cancel()
        actionJob = null
        working = null
        slot.clear()
        val p = phase
        if (p is LiftPhase.Lifted && !immediate) {
            leaving = true
            scope.launch {
                progress.animateTo(0f, motion().effectsFast())
                if (phase === p) clear()
            }
        } else {
            clear()
        }
    }

    private fun clear() {
        phase = LiftPhase.Idle
        leaving = false
        made = null
        scope.launch { progress.snapTo(0f) }
    }

    /** Frees what is held (the viewer closing). */
    fun release() {
        job?.cancel()
        warmJob?.cancel()
        actionJob?.cancel()
        slot.clear()
        made = null
        phase = LiftPhase.Idle
    }

    fun copy() = make(LiftJob.COPY) { out, file -> out.copy(file) }

    fun share() = make(LiftJob.SHARE) { out, file -> out.share(file) }

    fun save() = make(LiftJob.SAVE) { out, file -> out.save(file) }

    /** Opens the Cut out screen on the same photo with the same subject. */
    fun edit() {
        val p = phase as? LiftPhase.Lifted ?: return
        edit(p.item, p.press)
        dismiss(immediate = true)
    }

    private fun make(job: LiftJob, then: suspend (CutoutOutputs, File) -> Boolean) {
        val p = phase as? LiftPhase.Lifted ?: return
        if (working != null || leaving) return
        working = job
        actionJob = scope.launch {
            val self = currentCoroutineContext()[Job]
            try {
                // The same PNG as the Cut out screen makes for this subject: made at the size the file needs, once per lift.
                val file = made?.takeIf { it.first === p.result && it.second.isFile }?.second
                    ?: withContext(Dispatchers.IO) { CutoutExport.write(context, p.item, p.result, 0f, false) { self?.isActive != true } }.also { made = p.result to it }
                val ok = then(outputs(p.item), file)
                buzz(if (ok) LiftBuzz.LIFTED else LiftBuzz.NOTHING_THERE)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "make: $job failed for id=${p.item.id}", t)
                outputs(p.item).let { it.tell(if (CutoutFailure.of(t) == CutoutFailure.MEMORY) CutoutText.failureTitle(CutoutFailure.MEMORY) else failureText(job)) }
                buzz(LiftBuzz.NOTHING_THERE)
            } finally {
                working = null
            }
        }
    }

    private fun failureText(job: LiftJob) = when (job) {
        LiftJob.COPY -> CutoutText.COULD_NOT_COPY
        LiftJob.SHARE -> CutoutText.COULD_NOT_SHARE
        LiftJob.SAVE -> CutoutText.COULD_NOT_SAVE
    }

    private companion object {
        const val TAG = "SubjectLift"
    }
}

/** One [SubjectLift] for a viewer. [covers]: the page is covered right now; [onEdit]: open the Cut out screen for this photo and subject. */
@Composable
internal fun rememberSubjectLift(
    covers: (MediaItem) -> Boolean,
    say: (String) -> Unit,
    sayCopyNote: (CopyNote) -> Unit,
    libraryChanged: () -> Unit,
    onEdit: (MediaItem, PressPoint?) -> Unit,
): SubjectLift {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics by rememberUpdatedState(LocalHaptics.current)
    val motion by rememberUpdatedState(LocalMotion.current)
    val downloads = rememberModelDownloads()
    val model by rememberModelUi(ModelCatalog.CUTOUT)
    val coversNow by rememberUpdatedState(covers)
    val sayNow by rememberUpdatedState(say)
    val noteNow by rememberUpdatedState(sayCopyNote)
    val changedNow by rememberUpdatedState(libraryChanged)
    val editNow by rememberUpdatedState(onEdit)
    val lift = remember {
        SubjectLift(
            context = context,
            scope = scope,
            buzz = { b ->
                haptics.perform(
                    when (b) {
                        LiftBuzz.PRESS -> HapticFeedbackType.LongPress
                        LiftBuzz.LIFTED -> HapticFeedbackType.Confirm
                        LiftBuzz.NOTHING_THERE -> HapticFeedbackType.Reject
                    },
                )
            },
            ask = LiftAskPolicy(PrefsLiftAskStore(context)),
            covers = { coversNow(it) },
            modelUi = { model },
            askModel = { onNotNow -> downloads.request(ModelCatalog.CUTOUT, onNotNow = onNotNow) },
            outputs = { item -> CutoutOutputs(context, item, { sayNow(it) }, { changedNow() }, { noteNow(it) }) },
            edit = { item, press -> editNow(item, press) },
            motion = { motion },
        )
    }
    DisposableEffect(lift) { onDispose { lift.release() } }
    // The page went back under its cover (the app was left): the lifted picture, its outline and its shadow go at once, with no fade.
    LaunchedEffect(lift) {
        snapshotFlow { lift.item?.let { coversNow(it) } == true }.collect { if (it) lift.dismiss(immediate = true) }
    }
    return lift
}
