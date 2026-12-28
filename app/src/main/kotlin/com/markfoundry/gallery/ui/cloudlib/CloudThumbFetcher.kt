package com.markfoundry.gallery.ui.cloudlib

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import com.markfoundry.gallery.backup.cloud.library.ThumbResult
import com.markfoundry.gallery.backup.cloud.library.ThumbSource
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.thumbs.ThumbBlur
import com.markfoundry.gallery.ui.thumbs.blurred
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A request for the picture of one item of the cloud library, about [sizePx] on its long side. [id] is the object's id (opaque, never logged).
 * [isPrivate]: the entry is in a private folder, so only the blurred tile is made, under its own key, and the sharp picture never reaches a
 * cache. [hasThumb] false: the bucket holds no thumbnail, so the placeholder is drawn and nothing is asked of the bucket. [paper] and [ink] are the
 * placeholder's colours (the theme's, as ARGB), part of the key so a change of theme draws the tiles again.
 */
data class CloudThumb(
    val id: String,
    val sizePx: Int,
    val isPrivate: Boolean,
    val video: Boolean,
    val hasThumb: Boolean,
    val paper: Int,
    val ink: Int,
) {
    val cacheKey: String get() = "cloud:$id@$sizePx" + (if (isPrivate) "~blur" else "") + (if (hasThumb) "" else "~none") + "#${paper xor (ink * 31)}"
}

class CloudThumbKeyer : Keyer<CloudThumb> {
    override fun key(data: CloudThumb, options: Options): String = data.cacheKey
}

/**
 * Makes a tile of the cloud library: the thumbnail opened in memory by [ThumbSource] (a sealed copy on disk is its business, a plain one never is),
 * decoded scaled, blurred when the entry is private, or the placeholder when the bucket has none, it does not open, or it cannot be had now.
 * Nothing is written to disk: the picture lives in the loader's bounded memory cache and is gone with it. A request for a private entry returns the
 * blurred picture or nothing, never the sharp one, whatever the blur does (an exception leaves before anything is returned).
 */
class CloudThumbFetcher(
    private val data: CloudThumb,
    private val source: ThumbSource,
    private val allowMetered: Boolean,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val result = if (data.hasThumb) source.jpeg(data.id, allowMetered) else ThumbResult.None
        val bitmap = withContext(Dispatchers.Default) { made(result) } ?: return null
        return ImageFetchResult(image = bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK)
    }

    private fun made(result: ThumbResult): Bitmap? = try {
        when (result) {
            is ThumbResult.Jpeg -> CloudThumbs.finished(data.isPrivate, decode(result.bytes)) { blurred(it) } ?: placeholder(damaged = true)
            ThumbResult.None -> placeholder(damaged = false)
            ThumbResult.Damaged -> placeholder(damaged = true)
            is ThumbResult.Unavailable -> placeholder(damaged = false)
        }
    } catch (e: Exception) {
        Log.w(TAG, "made: could not make a tile, ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "made: out of memory making a tile")
        null
    }

    private val px: Int get() = ThumbBlur.decodePx(data.sizePx, data.isPrivate)

    private fun decode(bytes: ByteArray): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val scale = CloudThumbs.scale(max(info.size.width, info.size.height), px)
            if (scale < 1f) decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
        }
    } catch (e: java.io.IOException) {
        null
    }

    /** The tile with no picture: the theme's paper, a photo or a video glyph, and for a thumbnail that did not open a small "!" in the corner. */
    private fun placeholder(damaged: Boolean): Bitmap {
        val side = CloudThumbs.placeholderPx(data.sizePx)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(data.paper)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = data.ink }
        val unit = side / 100f
        if (data.video) drawVideoGlyph(canvas, paint, unit) else drawPhotoGlyph(canvas, paint, unit)
        if (damaged) drawBang(canvas, paint, unit)
        return bitmap
    }

    private fun drawPhotoGlyph(canvas: Canvas, paint: Paint, unit: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4 * unit
        val frame = RectF(30 * unit, 32 * unit, 70 * unit, 66 * unit)
        canvas.drawRoundRect(frame, 5 * unit, 5 * unit, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(44 * unit, 44 * unit, 4 * unit, paint)
        val hills = Path().apply {
            moveTo(33 * unit, 62 * unit)
            lineTo(47 * unit, 50 * unit)
            lineTo(55 * unit, 57 * unit)
            lineTo(60 * unit, 53 * unit)
            lineTo(67 * unit, 62 * unit)
            close()
        }
        canvas.drawPath(hills, paint)
    }

    private fun drawVideoGlyph(canvas: Canvas, paint: Paint, unit: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4 * unit
        canvas.drawRoundRect(RectF(30 * unit, 32 * unit, 70 * unit, 66 * unit), 5 * unit, 5 * unit, paint)
        paint.style = Paint.Style.FILL
        val play = Path().apply {
            moveTo(46 * unit, 42 * unit)
            lineTo(46 * unit, 56 * unit)
            lineTo(58 * unit, 49 * unit)
            close()
        }
        canvas.drawPath(play, paint)
    }

    private fun drawBang(canvas: Canvas, paint: Paint, unit: Float) {
        paint.style = Paint.Style.FILL
        val cx = 82 * unit
        val cy = 18 * unit
        canvas.drawCircle(cx, cy, 9 * unit, paint)
        val knockout = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = data.paper }
        canvas.drawRoundRect(RectF(cx - 1.6f * unit, cy - 5 * unit, cx + 1.6f * unit, cy + 1.5f * unit), unit, unit, knockout)
        canvas.drawCircle(cx, cy + 4.5f * unit, 1.8f * unit, knockout)
    }

    class Factory(private val source: ThumbSource, private val allowMetered: Boolean) : Fetcher.Factory<CloudThumb> {
        override fun create(data: CloudThumb, options: Options, imageLoader: ImageLoader): Fetcher = CloudThumbFetcher(data, source, allowMetered)
    }

    private companion object {
        const val TAG = "CloudThumb"
    }
}

/** The pure rules of a cloud tile, tested without Android. */
object CloudThumbs {
    private const val PLACEHOLDER_PX = 128

    /** The placeholder is a few pixels of paper with a glyph on it, scaled up by the tile: never bigger than the picture would be. */
    fun placeholderPx(sizePx: Int): Int = min(PLACEHOLDER_PX, max(sizePx, 1))

    /**
     * What a request gets of the picture [made]: a sharp request, [made]; a private one only what [blur] makes of it, nothing when that fails. The sharp
     * picture of a private request is never returned, whatever the blur does.
     */
    fun <T : Any> finished(isPrivate: Boolean, made: T?, blur: (T) -> T?): T? = if (isPrivate) made?.let(blur) else made

    /** The factor that brings [longSide] down to [target]; never above 1 (a small picture is not enlarged). */
    fun scale(longSide: Int, target: Int): Float = if (longSide <= target || longSide <= 0) 1f else target.toFloat() / longSide
}

/** The loader the cloud tiles draw with: its own bounded memory cache (24 MB), no disk cache, shut down with the screen. Asked for again when mobile data is allowed. */
@Composable
fun rememberCloudImageLoader(thumbs: ThumbSource, allowMetered: Boolean): ImageLoader {
    val context = LocalContext.current
    val loader = remember(context, thumbs, allowMetered) {
        ImageLoader.Builder(context)
            .components {
                add(CloudThumbKeyer())
                add(CloudThumbFetcher.Factory(thumbs, allowMetered))
            }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_BYTES).build() }
            .diskCache(null)
            .build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    return loader
}

private const val MEMORY_BYTES = 24L * 1024 * 1024
