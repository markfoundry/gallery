package com.markfoundry.gallery.ui.editor

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.markfoundry.gallery.edit.Affine
import com.markfoundry.gallery.edit.EditPreview
import com.markfoundry.gallery.edit.EditState
import com.markfoundry.gallery.edit.FilterChoice
import com.markfoundry.gallery.edit.Filters
import com.markfoundry.gallery.edit.Geometry
import com.markfoundry.gallery.edit.IntRaster
import com.markfoundry.gallery.edit.Raster
import com.markfoundry.gallery.edit.RenderPlan
import com.markfoundry.gallery.edit.Renderer
import com.markfoundry.gallery.edit.SourceFrame
import com.markfoundry.gallery.edit.TextLabels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * One finished preview: the picture, the state it shows, and how it maps to the photo ([toOutput]: oriented pixel to
 * output pixel at [outW] x [outH]; the bitmap may be a smaller proxy of that).
 */
internal class Rendered(val image: ImageBitmap, val state: EditState, val toOutput: Affine, val outW: Int, val outH: Int)

/**
 * The editor's previews, all through the engine's one [Renderer] (design risk 10: what you see is what is saved).
 * Rendering runs on the default dispatcher in bands straight into a Bitmap and checks for cancellation between bands,
 * so a newer slider value never waits for a stale frame to finish.
 */
internal object PreviewRender {
    /** Long side of the screen-size proxy and of a settled preview. */
    const val PREVIEW_SIDE = 1440

    /** Long side while a slider or gesture is moving: a quarter of the pixels, so frames keep up with the finger. */
    const val DRAG_SIDE = 720

    /** Filter previews render from a proxy this big (5.14). */
    const val THUMB_SIDE = 128

    private const val BAND_ROWS = 48

    suspend fun output(p: EditPreview, state: EditState, maxSide: Int): Rendered =
        draw(p.raster, state) { Renderer.planPreview(state, p.frame, p.raster, maxSide, TextLabels) }

    /**
     * The crop tool's picture: the whole upright photo (flip and quarter turns, colour and markup applied) with no crop
     * and no straighten; the tool turns and frames it on screen.
     */
    suspend fun upright(p: EditPreview, state: EditState, maxSide: Int): Rendered {
        val s = uprightState(state)
        return draw(p.raster, s) { Renderer.planPreview(s, p.frame, p.raster, maxSide, TextLabels) }
    }

    /** What [upright] renders for [state]: the same picture for every crop and straighten. */
    fun uprightState(state: EditState): EditState =
        state.copy(geometry = Geometry(quarterTurns = state.geometry.quarterTurns, flipH = state.geometry.flipH))

    /**
     * One preview per filter (5.14) of [state] at the default intensity, from [proxy] (a [THUMB_SIDE] copy of the
     * preview). Markup is left out: at 64 dp it is noise.
     */
    suspend fun filterThumbs(frame: SourceFrame, proxy: IntRaster, state: EditState): Map<String, ImageBitmap> = withContext(Dispatchers.Default) {
        val base = state.copy(marks = emptyList())
        Filters.all.associate { spec ->
            val s = base.copy(filter = FilterChoice(spec.id, FilterChoice.DEFAULT_INTENSITY))
            spec.id to draw(proxy, s) { Renderer.planPreview(s, frame, proxy, THUMB_SIDE) }.image
        }
    }

    /** Plans (text labels are drawn while planning) and renders off the main thread. */
    private suspend fun draw(src: Raster, state: EditState, planFor: () -> RenderPlan): Rendered = withContext(Dispatchers.Default) {
        val context = currentCoroutineContext()
        val plan = planFor()
        val bitmap = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888)
        Renderer.renderBands(src, plan, BAND_ROWS) { px, y0, count ->
            context.ensureActive()
            bitmap.setPixels(px, 0, plan.width, 0, y0, plan.width, count)
        }
        bitmap.prepareToDraw()
        Rendered(bitmap.asImageBitmap(), state, plan.toOutput, plan.width, plan.height)
    }
}
