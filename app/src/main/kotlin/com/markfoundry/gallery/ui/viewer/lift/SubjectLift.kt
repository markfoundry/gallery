package com.markfoundry.gallery.ui.viewer.lift

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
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
import coil3.SingletonImageLoader
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CopyNote
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.cutout.BitmapPixelSource
import com.markfoundry.gallery.ml.cutout.CachedLift
import com.markfoundry.gallery.ml.cutout.CutoutFailure
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.CutoutRunner
import com.markfoundry.gallery.ml.cutout.LiftBackend
import com.markfoundry.gallery.ml.cutout.PressPoint
import com.markfoundry.gallery.ml.cutout.SubjectKey
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.models.rememberModelDownloads
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.thumbs.ThumbVersions
import com.markfoundry.gallery.ui.viewer.cutout.CutoutExport
import com.markfoundry.gallery.ui.viewer.cutout.CutoutOutputs
import com.markfoundry.gallery.ui.viewer.cutout.CutoutText
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** The lift's reading of the photo and its model, on the phone: the preview from the slot or the decoder, the answers through the shared cache. */
internal class AndroidLiftBackend(
    private val context: Context,
    private val item: MediaItem,
    private val slot: PreviewSlot<BitmapPixelSource>,
    private val stamp: LiftStamp,
) : LiftBackend<BitmapPixelSource> {
    override fun decode() = slot.take(stamp) ?: BitmapPixelSource(CutoutRunner.decodePreview(context, item))

    override fun hasPass1() = CutoutRunner.hasPass1(item)

    override fun matte(preview: BitmapPixelSource, cancelled: () -> Boolean) = CutoutRunner.computePass1(context, item, preview.bitmap, cancelled)

    override fun keepPass1(pass1: CutoutResult) = CutoutRunner.keepPass1(item, pass1)

    override fun choose(pass1: CutoutResult, press: PressPoint?) = CutoutRunner.choose(pass1, press)

    override fun subject(pass1: CutoutResult, label: Int, preview: BitmapPixelSource, cancelled: () -> Boolean) =
        CutoutRunner.computeSubject(context, item, pass1, label, preview.bitmap, cancelled)

    override fun keepSubject(label: Int, cut: CutoutResult) = CutoutRunner.keepSubject(item, label, cut)

    override fun cached(press: PressPoint?): CachedLift? {
        val pass1 = CutoutRunner.cachedPass1(item) ?: return null
        val label = CutoutRunner.choose(pass1, press) ?: return null
        val cut = CutoutRunner.cachedSubject(item, label, pass1) ?: return null
        return CachedLift(label, cut)
    }
}

/** The one remembered bit of the lift, in the app's private hints file (the scroller's hint lives there too): no new store. */
internal class PrefsLiftAskStore(private val prefs: SharedPreferences) : LiftAskStore {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    override var declined: Boolean
        get() = prefs.getBoolean(KEY, false)
        set(value) = prefs.edit().putBoolean(KEY, value).apply()

    companion object {
        const val FILE = "grid_hints"
        const val KEY = "liftAskDeclined"
    }
}

/**
 * The lift of one viewer as the screens see it: [LiftFlow] (the state and the rules) on the phone. The gesture is in
 * [SubjectLiftOverlay], the decisions are the pure ones of `LiftPolicy.kt`, the order of the model's steps is `SubjectLifter`.
 */
@Stable
internal class SubjectLift(
    private val context: Context,
    private val scope: CoroutineScope,
    private val buzzWith: (LiftBuzz) -> Unit,
    override val ask: LiftAskPolicy,
    /** The library's photo for an id as it is now (null when it is gone from it). Read again at every step. */
    private val liveItem: (Long) -> MediaItem?,
    /** The page is covered right now (read again at every step: leaving the app covers a page while the work runs). */
    private val coversPage: (MediaItem) -> Boolean,
    private val modelUi: () -> ModelUi?,
    private val pagerSettled: () -> Boolean,
    private val askModelWith: (onNotNow: () -> Unit) -> Unit,
    private val outputs: (MediaItem) -> CutoutOutputs,
    private val editWith: (MediaItem, PressPoint?) -> Unit,
    private val motion: () -> MotionTokens,
    private val sdk: Int = Build.VERSION.SDK_INT,
) : LiftHost<BitmapPixelSource, LiftArt> {
    /** 0 to 1: how far the lift has come (the dim, the rise, the shadow and the outline follow it). Read at draw time. */
    val progress = Animatable(0f)

    private val flow = LiftFlow(scope, Dispatchers.Default, Dispatchers.IO, this)

    val phase: LiftPhase<LiftArt> get() = flow.phase
    val leaving: Boolean get() = flow.leaving
    val working: LiftJob? get() = flow.working
    val active: Boolean get() = flow.active
    val item: MediaItem? get() = flow.item

    fun isActive(itemId: Long): Boolean = flow.isActive(itemId)

    fun warm(item: MediaItem) = flow.warm(item)

    fun cancelWarm() = flow.cancelWarm()

    fun press(item: MediaItem, press: PressPoint?, u: Float, v: Float): Boolean = flow.press(item, press, u, v)

    fun liftMain(item: MediaItem): Boolean = flow.liftMain(item)

    fun dismiss(immediate: Boolean = false) = flow.dismiss(immediate)

    fun needsDrop(): Boolean = flow.needsDrop()

    fun mayKeep(key: SubjectKey): Boolean = flow.mayKeep(key)

    /** A write to [item] is about to start (Trash, the Vault, a move, a Rotate): the lift and what the model kept of it go first. */
    fun photoChanging(item: MediaItem) = flow.photoChanging(item)

    /** [item]'s file was replaced in place (a Rotate that kept its size): its write count moves and the lift of the old file goes. */
    fun fileReplaced(item: MediaItem) = flow.fileReplaced(item)

    fun dropLost() = flow.dropLost()

    fun release() = flow.release()

    fun trim() = flow.trim()

    fun copy() = flow.copy()

    fun share() = flow.share()

    fun save() = flow.save()

    fun edit() = flow.edit()

    // The phone, for the flow.
    override fun live(id: Long): MediaItem? = liveItem(id)

    override fun stamp(item: MediaItem) = LiftStamp.of(item, ThumbVersions.of(item.uri.toString()))

    override fun covers(item: MediaItem) = coversPage(item)

    override fun supports(item: MediaItem): Boolean = LiftGate.supported(item, sdk)

    override fun model(): ModelUi? = modelUi()

    override fun settled(): Boolean = pagerSettled()

    override fun askModel(onNotNow: () -> Unit) = askModelWith(onNotNow)

    override fun buzz(buzz: LiftBuzz) = buzzWith(buzz)

    override fun backend(item: MediaItem, slot: PreviewSlot<BitmapPixelSource>, stamp: LiftStamp): LiftBackend<BitmapPixelSource> =
        AndroidLiftBackend(context, item, slot, stamp)

    override fun buildArt(preview: BitmapPixelSource, result: CutoutResult, cancelled: () -> Boolean): LiftArt? = LiftArtBuilder.build(preview, result, cancelled)

    override fun forget(item: MediaItem) = CutoutRunner.forget(item)

    override fun cacheKey(item: MediaItem): SubjectKey = CutoutRunner.key(item)

    override fun cachedKeys(): List<SubjectKey> = CutoutRunner.cachedKeys()

    override fun retainCached(keep: (SubjectKey) -> Boolean) = CutoutRunner.retain(keep)

    // Main thread (Coil's memory cache is not locked for us): the viewer calls this from its own scope.
    override fun replaced(item: MediaItem) = ThumbVersions.replaced(SingletonImageLoader.get(context).memoryCache, item.uri.toString())

    // The file sits in a folder made for it alone; the folder goes with it when it is empty.
    override fun discard(file: File) {
        file.delete()
        file.parentFile?.delete()
    }

    override suspend fun appear() {
        progress.snapTo(0f)
        progress.animateTo(1f, motion().spatial())
    }

    override suspend fun leave() {
        progress.animateTo(0f, motion().effectsFast())
    }

    override fun reset() {
        scope.launch { progress.snapTo(0f) }
    }

    override fun write(item: MediaItem, result: CutoutResult, cancelled: () -> Boolean): File = CutoutExport.write(context, item, result, 0f, false, cancelled)

    override suspend fun deliver(job: LiftJob, item: MediaItem, file: File): Boolean {
        val out = outputs(item)
        return when (job) {
            LiftJob.COPY -> out.copy(file)
            LiftJob.SHARE -> out.share(file)
            LiftJob.SAVE -> out.save(file)
        }
    }

    override fun failed(job: LiftJob, item: MediaItem, t: Throwable) {
        val text = if (CutoutFailure.of(t) == CutoutFailure.MEMORY) {
            CutoutText.failureTitle(CutoutFailure.MEMORY)
        } else {
            when (job) {
                LiftJob.COPY -> CutoutText.COULD_NOT_COPY
                LiftJob.SHARE -> CutoutText.COULD_NOT_SHARE
                LiftJob.SAVE -> CutoutText.COULD_NOT_SAVE
            }
        }
        outputs(item).tell(text)
    }

    override fun edit(item: MediaItem, press: PressPoint?) = editWith(item, press)
}

/**
 * One [SubjectLift] for a viewer. [live]: the library's photo for an id now (the lift drops what it holds for a photo that is gone or
 * changed); [covers]: the page is covered right now; [settled]: the pager is at rest; [onEdit]: open the Cut out screen for this photo
 * and subject.
 */
@Composable
internal fun rememberSubjectLift(
    live: (Long) -> MediaItem?,
    covers: (MediaItem) -> Boolean,
    settled: () -> Boolean,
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
    // Null until the first answer about the file: a press before it does nothing (the sheet is for a file that is really missing).
    var model by remember { mutableStateOf<ModelUi?>(null) }
    LaunchedEffect(Unit) { ModelRuntime.get(context).ui(ModelCatalog.CUTOUT).collect { model = it } }
    val liveNow by rememberUpdatedState(live)
    val coversNow by rememberUpdatedState(covers)
    val settledNow by rememberUpdatedState(settled)
    val sayNow by rememberUpdatedState(say)
    val noteNow by rememberUpdatedState(sayCopyNote)
    val changedNow by rememberUpdatedState(libraryChanged)
    val editNow by rememberUpdatedState(onEdit)
    val lift = remember {
        SubjectLift(
            context = context,
            scope = scope,
            buzzWith = { b ->
                haptics.perform(
                    when (b) {
                        LiftBuzz.PRESS -> HapticFeedbackType.LongPress
                        LiftBuzz.LIFTED -> HapticFeedbackType.Confirm
                        LiftBuzz.NOTHING_THERE -> HapticFeedbackType.Reject
                    },
                )
            },
            ask = LiftAskPolicy(PrefsLiftAskStore(context)),
            liveItem = { liveNow(it) },
            coversPage = { coversNow(it) },
            modelUi = { model },
            pagerSettled = { settledNow() },
            askModelWith = { onNotNow -> downloads.request(ModelCatalog.CUTOUT, onNotNow = onNotNow) },
            outputs = { item -> CutoutOutputs(context, item, { sayNow(it) }, { changedNow() }, { noteNow(it) }) },
            editWith = { item, press -> editNow(item, press) },
            motion = { motion },
        )
    }
    DisposableEffect(lift) { onDispose { lift.release() } }
    // What the Cut out screen computes is held to the same rule as the lift's: nothing is kept for a page that is covered or a photo that has changed.
    DisposableEffect(lift) {
        val before = CutoutRunner.cache.mayKeep
        val gate: (SubjectKey) -> Boolean = lift::mayKeep
        CutoutRunner.cache.mayKeep = gate
        onDispose { if (CutoutRunner.cache.mayKeep === gate) CutoutRunner.cache.mayKeep = before }
    }
    // A page that went back under its cover (the app was left), or a photo that was trashed, moved, rotated or edited under the lift:
    // what is lifted, its outline and its shadow go at once, with no fade, and nothing of the photo is kept.
    LaunchedEffect(lift) {
        snapshotFlow { lift.needsDrop() }.collect { if (it) lift.dropLost() }
    }
    // The phone is short of memory: the kept pictures go.
    DisposableEffect(lift) {
        val callbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = lift.trim()

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = lift.trim()
        }
        context.registerComponentCallbacks(callbacks)
        onDispose { context.unregisterComponentCallbacks(callbacks) }
    }
    return lift
}
