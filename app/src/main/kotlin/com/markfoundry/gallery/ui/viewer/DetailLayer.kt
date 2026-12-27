package com.markfoundry.gallery.ui.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.exifinterface.media.ExifInterface
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.DetailPlan
import com.markfoundry.gallery.domain.FRect
import com.markfoundry.gallery.domain.ZoomMath
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** A decoded piece of the original and where it sits on the picture (fractions of the displayed picture). */
private class Tile(val bitmap: Bitmap, val at: FRect, val rotation: Int, val plan: DetailPlan.Plan)

/**
 * Sharp detail for a zoomed photo. The screen-sized image underneath goes soft past about 1.1x; once the
 * fingers rest, the visible part of the original file is decoded with BitmapRegionDecoder at just enough
 * resolution for the screen, and drawn on top. Memory stays around a few screens of pixels whatever the
 * photo's size (a 50 MP original is never decoded whole). Drawn inside the zoomed layer, so it moves with it.
 */
@Composable
internal fun DetailLayer(item: MediaItem, state: ZoomState, active: Boolean) {
    val context = LocalContext.current
    var tile by remember(item.id) { mutableStateOf<Tile?>(null) }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG) }

    LaunchedEffect(item.id, active) {
        if (!active) {
            tile = null
            return@LaunchedEffect
        }
        // Open the file only once the user actually zooms in.
        snapshotFlow { state.scale > ZOOM_START }.first { it }
        val source = withContext(Dispatchers.IO) { DetailSource.open(context, item.uri) } ?: return@LaunchedEffect
        try {
            // The decoder's view of the picture must match what is on screen, or the tile would be misplaced.
            val shown = state.imageSize
            val turned = source.rotation == 90 || source.rotation == 270
            val fileAspect = if (turned) source.height.toFloat() / source.width else source.width.toFloat() / source.height
            if (shown.height <= 0f || abs(shown.width / shown.height - fileAspect) / fileAspect > 0.02f) return@LaunchedEffect

            snapshotFlow { Frame(state.scale, state.offset.x, state.offset.y, state.content.width, state.content.height, state.container.width, state.container.height) }
                .collectLatest { f ->
                    if (f.scale <= ZOOM_START) {
                        tile = null
                        return@collectLatest
                    }
                    // Wait for the fingers (or the animation) to rest.
                    delay(SETTLE_MS)
                    val visible = ZoomMath.visibleFraction(f.contentW, f.contentH, f.scale, f.x, f.y, f.containerW, f.containerH)
                    val screenPxW = visible.width * f.contentW * f.scale
                    val plan = DetailPlan.plan(visible, source.width, source.height, source.rotation, screenPxW) ?: return@collectLatest
                    if (tile?.plan == plan) return@collectLatest
                    // The screen-sized image already has every pixel this zoom can show.
                    if (shown.width >= f.contentW * f.scale * 0.95f) return@collectLatest
                    val bitmap = withContext(Dispatchers.IO) { source.decode(plan) } ?: return@collectLatest
                    tile = Tile(bitmap, DetailPlan.displayFraction(plan, source.width, source.height, source.rotation), source.rotation, plan)
                }
        } finally {
            tile = null
            // NonCancellable first, the dispatcher inside it: switching dispatchers in the same step would throw on the way back from a cancelled coroutine.
            withContext(NonCancellable) { withContext(Dispatchers.IO) { source.close() } }
        }
    }

    Canvas(Modifier.fillMaxSize()) {
        val t = tile ?: return@Canvas
        val l = t.at.left * size.width
        val tp = t.at.top * size.height
        val w = t.at.width * size.width
        val h = t.at.height * size.height
        drawIntoCanvas { canvas ->
            val c = canvas.nativeCanvas
            c.save()
            c.translate(l + w / 2f, tp + h / 2f)
            c.rotate(t.rotation.toFloat())
            // The bitmap is in file orientation: swap the box for quarter turns.
            val (bw, bh) = if (t.rotation == 90 || t.rotation == 270) h to w else w to h
            c.drawBitmap(t.bitmap, null, RectF(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f), paint)
            c.restore()
        }
    }
}

private data class Frame(
    val scale: Float, val x: Float, val y: Float,
    val contentW: Float, val contentH: Float, val containerW: Float, val containerH: Float,
)

/** The original file opened for region decoding, with its EXIF rotation. */
private class DetailSource(
    private val pfd: ParcelFileDescriptor,
    private val decoder: BitmapRegionDecoder,
    val rotation: Int,
) {
    val width: Int = decoder.width
    val height: Int = decoder.height

    fun decode(plan: DetailPlan.Plan): Bitmap? = runCatching {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = plan.sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        decoder.decodeRegion(Rect(plan.left, plan.top, plan.right, plan.bottom), opts)
    }.getOrNull()

    fun close() {
        quietly { decoder.recycle() }
        quietly { pfd.close() }
    }

    companion object {
        fun open(context: Context, uri: Uri): DetailSource? {
            val resolver = context.contentResolver
            val exif = runCatching { resolver.openInputStream(uri)?.use { ExifInterface(it) } }.getOrNull()
            // Mirrored photos are rare; leave them to the screen-sized image rather than draw them wrong.
            if (exif?.isFlipped == true) return null
            val rotation = exif?.rotationDegrees ?: 0
            val pfd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
            val decoder = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(pfd)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false)
                }
            }.getOrNull()
            if (decoder == null) {
                quietly { pfd.close() }
                return null
            }
            return DetailSource(pfd, decoder, rotation)
        }
    }
}

private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        // Closing a file that is already gone: nothing to do.
    }
}

/** Above this zoom the sharp detail layer is drawn over the photo (the lift's picture is judged against it). */
internal const val ZOOM_START = 1.1f
private const val SETTLE_MS = 140L
