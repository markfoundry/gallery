package com.markfoundry.gallery.ui.viewer.cutout

import android.content.Context
import android.graphics.Bitmap
import com.markfoundry.gallery.log.Log
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CopyNote
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.cutout.BitmapPixelSource
import com.markfoundry.gallery.ml.cutout.CutoutFailure
import com.markfoundry.gallery.ml.cutout.CutoutRender
import com.markfoundry.gallery.ml.cutout.CutoutResult
import com.markfoundry.gallery.ml.cutout.CutoutRunner
import com.markfoundry.gallery.ml.cutout.refinedAlpha
import com.markfoundry.gallery.ml.cutout.PressPoint
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the cut-out screen is. */
internal sealed interface CutoutPhase {
    /** Reading the photo. */
    data object Loading : CutoutPhase

    /** The photo is on screen and the model is looking for the subject. */
    data object Finding : CutoutPhase

    /** The cut-out is on screen and can be changed and sent. */
    data object Ready : CutoutPhase

    data object NoSubject : CutoutPhase

    data class Failed(val reason: CutoutFailure) : CutoutPhase
}

/** What the person tapped that is being made right now (one at a time). */
internal enum class CutoutJob { SHARE, SAVE, COPY }

/**
 * The state of one cut-out screen: runs the model once, keeps the preview current as the person changes the soft edge
 * or the sticker border, and makes the PNG for Share, Save and Copy. Everything slow runs off the main thread in
 * [scope] (the screen's own: leaving the screen cancels it), and nothing here touches the original photo.
 */
@Stable
internal class CutoutSession(
    private val context: Context,
    val item: MediaItem,
    private val scope: CoroutineScope,
    /** A line to show in the screen's snackbar. */
    private val say: (String) -> Unit,
    /** The library has a new item (after Save): the shell should read it again. */
    private val libraryChanged: () -> Unit,
    /** Share, Save or Copy ended: true when it did what was asked (for the haptic). */
    private val finished: (Boolean) -> Unit,
    /** The saved copy landed in a folder that is not blurred although the photo's is (blurfix2). */
    private val sayCopyNote: (CopyNote) -> Unit = { say(it.message) },
    /** The part of the photo to cut out (the lift's Edit): null is every subject that is not a speck. A press that finds nothing any more falls back to that. */
    private val pick: PressPoint? = null,
) {
    private val outputs = CutoutOutputs(context, item, say, libraryChanged, sayCopyNote)

    var phase: CutoutPhase by mutableStateOf(CutoutPhase.Loading)
        private set

    /**
     * [start] has been called and the model was usable: the screen is the cut-out's own (see [CutoutModelGate]). A failure of the
     * model itself puts it back, so the screen can ask for the file again.
     */
    var begun: Boolean by mutableStateOf(false)
        private set

    /** The photo at screen size, shown dimmed while the model works. */
    var photo: Bitmap? by mutableStateOf(null)
        private set

    /** The cut-out as drawn now (with the soft edge and the sticker border applied), at screen size. */
    var cutout: Bitmap? by mutableStateOf(null)
        private set

    var background by mutableStateOf(CutoutBackground.TRANSPARENT)

    /** "Soften edge", 0 to 1. */
    var softness by mutableFloatStateOf(0f)

    var sticker by mutableStateOf(false)

    var working: CutoutJob? by mutableStateOf(null)
        private set

    /** Previews are drawn one at a time (and the first one the same way), apart from the model's run. */
    private val drawing = Dispatchers.Default.limitedParallelism(1)

    private var result: CutoutResult? = null
    private var runJob: Job? = null
    private var previewJob: Job? = null
    private var made: Triple<Float, Boolean, File>? = null

    /** Starts (or restarts, after a failure) looking for the subject. */
    fun start() {
        begun = true
        runJob?.cancel()
        previewJob?.cancel()
        phase = CutoutPhase.Loading
        runJob = scope.launch {
            try {
                val job = currentCoroutineContext()[Job]
                val cancelled = { job?.isActive != true }
                val preview = withContext(Dispatchers.IO) { CutoutRunner.decodePreview(context, item) }
                photo = preview
                phase = CutoutPhase.Finding
                val whole = withContext(Dispatchers.Default) { CutoutRunner.findSubject(context, item, preview, cancelled) }
                // The lift's Edit hands over the pressed subject, which needs no verdict: the person already found it.
                val label = pick?.let { CutoutRunner.choose(whole, it) }
                if (label == null && !whole.hasSubject) {
                    phase = CutoutPhase.NoSubject
                    return@launch
                }
                val found = withContext(Dispatchers.Default) {
                    if (label != null) CutoutRunner.subject(context, item, whole, label, preview, cancelled) else whole // no pick: everything the model found, as it is
                }
                result = found
                // The first picture is drawn before the screen switches, so the reveal never shows an empty frame.
                val amount = softness
                val withBorder = sticker
                // The slow step (the edge made to follow the photo) is done once; each slider value only softens, blurs and draws.
                val base = withContext(drawing) { refinedAlpha(BitmapPixelSource(preview), found, cancelled) }
                cutout = withContext(drawing) { render(preview, base, amount, withBorder, cancelled) }
                phase = CutoutPhase.Ready
                keepPreviewCurrent(preview, base, amount to withBorder)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "start: id=${item.id} failed", t)
                val reason = CutoutFailure.of(t)
                phase = CutoutPhase.Failed(reason)
                if (reason == CutoutFailure.MODEL) {
                    // The model file was not usable (gone, changed, unreadable). Let the screen look at it again: if the file is
                    // not there or not the pinned one it shows the model panel (and its Download) instead of a dead end.
                    begun = false
                    ModelRuntime.get(context).modelsChanged(ModelCatalog.CUTOUT)
                }
            }
        }
    }

    /**
     * Draws the preview again whenever the soft edge or the sticker changes; a newer change replaces an older one,
     * which stops at its next row (the render looks at its job). [shown] is what [cutout] already shows, so the value
     * the flow starts with is not drawn a second time. Redraws run one at a time: a phone short on memory must not hold
     * two sets of working arrays.
     */
    private fun keepPreviewCurrent(preview: Bitmap, base: ByteArray, shown: Pair<Float, Boolean>) {
        var drawn = shown
        previewJob = scope.launch {
            snapshotFlow { softness to sticker }.collectLatest { want ->
                if (want == drawn) return@collectLatest
                // A tiny wait so a dragged slider does not draw every value it passes.
                delay(PREVIEW_DELAY_MS)
                val job = currentCoroutineContext()[Job]
                val next = try {
                    withContext(drawing) { render(preview, base, want.first, want.second) { job?.isActive != true } }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.w(TAG, "keepPreviewCurrent: could not draw", t)
                    return@collectLatest
                }
                cutout = next
                drawn = want
            }
        }
    }

    /** The picture for one setting. [cancelled] is looked at before any work, through the setup and between rows, and before the bitmap is made. */
    private fun render(preview: Bitmap, base: ByteArray, amount: Float, withBorder: Boolean, cancelled: () -> Boolean = { false }): Bitmap {
        val render = CutoutRender(BitmapPixelSource(preview), base, amount, withBorder, cancelled)
        if (cancelled()) throw CancellationException("Preview cancelled")
        val out = Bitmap.createBitmap(render.width, render.height, Bitmap.Config.ARGB_8888)
        val row = IntArray(render.width)
        for (y in 0 until render.height) {
            if (cancelled()) throw CancellationException("Preview cancelled")
            render.readRow(y, row)
            out.setPixels(row, 0, render.width, 0, y, render.width, 1)
        }
        return out
    }

    fun share() = make(CutoutJob.SHARE, CutoutText.COULD_NOT_SHARE) { file -> outputs.share(file) }

    fun saveCopy() = make(CutoutJob.SAVE, CutoutText.COULD_NOT_SAVE) { file -> outputs.save(file) }

    fun copy() = make(CutoutJob.COPY, CutoutText.COULD_NOT_COPY) { file -> outputs.copy(file) }

    private fun make(job: CutoutJob, failure: String, then: suspend (File) -> Boolean) {
        val found = result ?: return
        if (working != null) return
        working = job
        scope.launch {
            try {
                val amount = softness
                val withBorder = sticker
                val cached = made?.takeIf { it.first == amount && it.second == withBorder && it.third.isFile }?.third
                val file = cached ?: run {
                    val coroutine = currentCoroutineContext()[Job]
                    withContext(Dispatchers.IO) { CutoutExport.write(context, item, found, amount, withBorder) { coroutine?.isActive != true } }
                        .also { made = Triple(amount, withBorder, it) }
                }
                finished(then(file))
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "make: $job failed for id=${item.id}", t)
                say(if (CutoutFailure.of(t) == CutoutFailure.MEMORY) CutoutText.failureTitle(CutoutFailure.MEMORY) else failure)
                finished(false)
            } finally {
                working = null
            }
        }
    }

    private companion object {
        const val TAG = "CutoutSession"
        const val PREVIEW_DELAY_MS = 40L
    }
}
