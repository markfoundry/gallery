package com.markfoundry.gallery.ui.cloudlib

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.util.Size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.ui.thumbs.ThumbBlur
import com.markfoundry.gallery.ui.thumbs.blurred
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.MarksPending
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbResult
import com.markfoundry.sealedbucket.backup.cloud.library.ThumbSource
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A request for the picture of one item of the cloud library, about [sizePx] on its long side. [id] is the object's id (opaque, never logged).
 * [isPrivate]: the entry is in a private folder, so only the blurred tile is made, under its own key, and the sharp picture never reaches a
 * cache. [hasThumb] false: the bucket holds no thumbnail, so the placeholder is drawn and nothing is asked of the bucket. [marks] (see
 * [CloudThumbs.MARK_PHONE]) and [older] are drawn on the tile after the blur, as MediaGrid has no marks of its own. [paper] and [ink] are the
 * placeholder's colours (the theme's, as ARGB): all of these are part of the key, so a change of theme or of what is known draws the tile again.
 * [meteredOk]: this one picture may come over mobile data (the viewer's page whose own file the user allowed); not part of the key, as the
 * picture is the same. [wake]: how many times the screen came back after a stop. A tile asked while it was off got nothing, or the "not now"
 * placeholder, which is never kept ([CloudThumbs.keep]), so the next [wake] asks again; a kept picture comes from memory, as the key is the same.
 * [phone]: the list says the file is on this phone, so the phone's own file is asked first (docs/CLOUD_BACKUP.md 13.9; a private one is blurred as
 * any other); null: the list does not know yet ([MarksPending]), so the phone is asked first too, for a while ([CloudThumbs.answer]). Only true is
 * part of the key, so a list that learns it draws the tile again from the phone, and one that learns it is not keeps the tile it has.
 */
data class CloudThumb(
    val id: String,
    val sizePx: Int,
    val isPrivate: Boolean,
    val video: Boolean,
    val hasThumb: Boolean,
    val paper: Int,
    val ink: Int,
    val marks: Int = 0,
    val older: Int = 0,
    // Days left in "Deleted from cloud", drawn on the tile; 0: none.
    val days: Int = 0,
    val meteredOk: Boolean = false,
    val wake: Int = 0,
    val phone: Boolean? = false,
) {
    val cacheKey: String
        get() = "cloud:$id@$sizePx" + (if (isPrivate) "~blur" else "") + (if (hasThumb) "" else "~none") + (if (marks != 0) "~m$marks" else "") +
            (if (older > 0) "~o$older" else "") + (if (days > 0) "~d$days" else "") + (if (phone == true) "~p" else "") + "#${paper xor (ink * 31)}"
}

class CloudThumbKeyer : Keyer<CloudThumb> {
    override fun key(data: CloudThumb, options: Options): String = data.cacheKey
}

/** At most [lanes] requests to the bucket at once for one loader; a request that waits for a lane, or holds one, gives it up when it is cancelled. */
class LaneGate(val lanes: Int) {
    private val permits = Semaphore(lanes)

    suspend fun <T> run(block: suspend () -> T): T = permits.withPermit { block() }
}

/**
 * Makes a tile of the cloud library: the phone's own file when the list says it is on this phone or does not know yet ([CloudThumb.phone]), else the thumbnail opened in
 * memory by [ThumbSource] (a sealed copy on disk is its business, a plain one never is), decoded scaled, blurred when the entry is private, or the
 * placeholder when the bucket has none, it does not open, or it cannot be had now (a calm "not saved on this phone" one when the phone is offline, on
 * mobile data or the bucket does not answer); then the marks. Nothing is written to disk: the picture lives in the loader's bounded memory cache and
 * is gone with it. A request for a private entry returns the blurred picture or nothing, never the sharp one, whatever the blur does (an exception
 * leaves before anything is returned), from the phone as from the bucket.
 */
class CloudThumbFetcher(
    private val data: CloudThumb,
    private val source: ThumbSource,
    private val allowMetered: Boolean,
    private val gate: LaneGate,
    private val awake: () -> Boolean,
    /** The phone's own thumbnail of a content address, about a size in pixels; null when it cannot be had (the file went meanwhile). */
    private val phoneThumb: suspend (uri: String, px: Int) -> Bitmap?,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        // The phone's own file first, with no lane (no request); a tile that scrolls away is cancelled here, in line or in flight.
        val answer = CloudThumbs.answer(data, gate, awake, source, allowMetered) ?: return null
        if (answer is TileAnswer.Phone) {
            val phone = CloudThumbs.guarded { phoneThumb(answer.uri, ThumbBlur.decodePx(data.sizePx, data.isPrivate)) }
            val bitmap = phone?.let { withContext(Dispatchers.Default) { fromPhone(it) } }
            if (bitmap != null) return ImageFetchResult(image = bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
        }
        // Not on the phone, or its file could not be read: the bucket's side, as before (the lane is held for the request to the bucket only).
        val result = (answer as? TileAnswer.Bucket)?.result ?: CloudThumbs.fetch(data, gate, awake, source, allowMetered) ?: return null
        val bitmap = withContext(Dispatchers.Default) { made(result) } ?: return null
        // A picture that is not kept is drawn but never written to the loader's memory cache (Coil skips an image that is not shareable).
        return ImageFetchResult(image = bitmap.asImage(shareable = CloudThumbs.keep(result)), isSampled = false, dataSource = DataSource.NETWORK)
    }

    /** The phone's picture blurred when the entry is private (only the blurred one is returned), with the marks; null when that fails. */
    private fun fromPhone(picture: Bitmap): Bitmap? = try {
        CloudThumbs.finished(data.isPrivate, picture) { blurred(it) }?.let { Art.marked(it, data, damaged = false) }
    } catch (e: Exception) {
        Log.w(TAG, "fromPhone: could not make a tile, ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "fromPhone: out of memory making a tile")
        null
    }

    private fun made(result: ThumbResult): Bitmap? = try {
        var damaged = result is ThumbResult.Damaged
        val picture = when (result) {
            is ThumbResult.Jpeg -> CloudThumbs.finished(data.isPrivate, decode(result.bytes)) { blurred(it) } ?: Art.placeholder(data).also { damaged = true }
            is ThumbResult.Unavailable -> if (CloudThumbs.notSaved(result)) Art.notSaved(data) else Art.placeholder(data)
            ThumbResult.None, ThumbResult.Damaged -> Art.placeholder(data)
        }
        Art.marked(picture, data, damaged)
    } catch (e: Exception) {
        Log.w(TAG, "made: could not make a tile, ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.w(TAG, "made: out of memory making a tile")
        null
    }

    private fun decode(bytes: ByteArray): Bitmap? = try {
        val px = ThumbBlur.decodePx(data.sizePx, data.isPrivate)
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            // A tile with marks is drawn on, so its picture is made in software memory; the others may sit in the GPU's.
            if (data.marks != 0 || data.older > 0 || data.days > 0) decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = CloudThumbs.scale(max(info.size.width, info.size.height), px)
            if (scale < 1f) decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()), max(1, (info.size.height * scale).roundToInt()))
        }
    } catch (e: java.io.IOException) {
        null
    }

    class Factory(
        private val source: ThumbSource,
        private val allowMetered: Boolean,
        private val gate: LaneGate,
        private val awake: () -> Boolean,
        private val phoneThumb: suspend (uri: String, px: Int) -> Bitmap?,
    ) : Fetcher.Factory<CloudThumb> {
        override fun create(data: CloudThumb, options: Options, imageLoader: ImageLoader): Fetcher =
            CloudThumbFetcher(data, source, allowMetered, gate, awake, phoneThumb)
    }

    private companion object {
        const val TAG = "CloudThumb"
    }
}

/** What is drawn on a tile with the platform's canvas: the placeholder's glyph and the marks. Shapes are in hundredths of the tile. */
private object Art {
    private const val SCRIM = 0x8C000000.toInt()

    /** The glyph of a tile not saved on this phone, dimmed (about 40%): it is calm, not an error. */
    private const val NOT_SAVED_ALPHA = 102
    private const val LOST_SCRIM = 0x73000000
    private const val MIN_MARKED_PX = 128

    /** The calm tile of an item not saved on this phone while the bucket cannot be read: the placeholder's glyph dimmed, and a small cloud crossed out. */
    fun notSaved(data: CloudThumb): Bitmap {
        val bitmap = placeholder(data, NOT_SAVED_ALPHA)
        val canvas = Canvas(bitmap)
        val unit = bitmap.width / 100f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = data.ink }
        canvas.drawCircle(74 * unit, 82 * unit, 4 * unit, paint)
        canvas.drawCircle(80 * unit, 78 * unit, 5.5f * unit, paint)
        canvas.drawCircle(86 * unit, 82 * unit, 4 * unit, paint)
        canvas.drawRect(74 * unit, 82 * unit, 86 * unit, 86 * unit, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = data.paper
        paint.strokeWidth = 3.5f * unit
        canvas.drawLine(70 * unit, 72 * unit, 90 * unit, 90 * unit, paint)
        paint.color = data.ink
        paint.strokeWidth = 1.5f * unit
        canvas.drawLine(70 * unit, 72 * unit, 90 * unit, 90 * unit, paint)
        return bitmap
    }

    fun placeholder(data: CloudThumb, glyphAlpha: Int = 255): Bitmap {
        val side = CloudThumbs.placeholderPx(data.sizePx)
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(data.paper)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = data.ink
            alpha = glyphAlpha
        }
        val unit = side / 100f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4 * unit
        canvas.drawRoundRect(RectF(30 * unit, 32 * unit, 70 * unit, 66 * unit), 5 * unit, 5 * unit, paint)
        paint.style = Paint.Style.FILL
        if (data.video) {
            canvas.drawPath(polygon(unit, 46f to 42f, 46f to 56f, 58f to 49f), paint)
        } else {
            canvas.drawCircle(44 * unit, 44 * unit, 4 * unit, paint)
            canvas.drawPath(polygon(unit, 33f to 62f, 47f to 50f, 55f to 57f, 60f to 53f, 67f to 62f), paint)
        }
        return bitmap
    }

    private fun polygon(unit: Float, vararg points: Pair<Float, Float>): Path = Path().apply {
        points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * unit, y * unit) else lineTo(x * unit, y * unit) }
        close()
    }

    /** [picture] with the marks of [data] drawn on a copy of it (a small blurred picture is enlarged first, so the marks stay sharp); [picture] itself when there are none. */
    fun marked(picture: Bitmap, data: CloudThumb, damaged: Boolean): Bitmap {
        val lost = data.marks and CloudThumbs.MARK_LOST != 0
        val phone = data.marks and CloudThumbs.MARK_PHONE != 0
        val cloud = data.marks and CloudThumbs.MARK_CLOUD != 0
        if (!lost && !phone && !cloud && !damaged && data.older <= 0 && data.days <= 0) return picture
        val enlarged = if (max(picture.width, picture.height) < MIN_MARKED_PX) {
            val k = MIN_MARKED_PX.toFloat() / max(picture.width, picture.height)
            Bitmap.createScaledBitmap(picture, max(1, (picture.width * k).roundToInt()), max(1, (picture.height * k).roundToInt()), true)
        } else {
            picture
        }
        val target = enlarged.copy(Bitmap.Config.ARGB_8888, true) ?: return picture
        if (enlarged !== picture) enlarged.recycle()
        val canvas = Canvas(target)
        // A tile shows the middle square of its picture (it is cropped to fill), so the marks sit in that square, not at the picture's own corners.
        val side = min(target.width, target.height)
        val unit = side / 100f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (lost) drawLost(canvas, paint, target.width, target.height, unit)
        canvas.translate((target.width - side) / 2f, (target.height - side) / 2f)
        var slot = 0
        if (phone) drawPhone(canvas, paint, side - (13 + 26 * slot++) * unit, 13 * unit, unit)
        if (damaged) drawBang(canvas, paint, side - (13 + 26 * slot) * unit, 13 * unit, unit)
        if (data.older > 0) drawOlder(canvas, paint, "+${data.older}", side, side, unit)
        if (data.days > 0) drawOlder(canvas, paint, "${data.days}d", side, side, unit)
        if (cloud) drawCloud(canvas, paint, 13 * unit, side - 13 * unit, unit)
        return target
    }

    private fun drawLost(canvas: Canvas, paint: Paint, w: Int, h: Int, unit: Float) {
        paint.style = Paint.Style.FILL
        paint.color = LOST_SCRIM
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4 * unit
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = Color.WHITE
        val cx = w / 2f
        val cy = h / 2f
        canvas.drawCircle(cx, cy, 14 * unit, paint)
        canvas.drawLine(cx - 10 * unit, cy + 10 * unit, cx + 10 * unit, cy - 10 * unit, paint)
        paint.strokeCap = Paint.Cap.BUTT
    }

    /** The small cloud at the bottom start of a Photos tile that is only in the bucket: a dark disc with a white cloud. */
    private fun drawCloud(canvas: Canvas, paint: Paint, cx: Float, cy: Float, unit: Float) {
        paint.style = Paint.Style.FILL
        paint.color = SCRIM
        canvas.drawCircle(cx, cy, 11 * unit, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(cx - 3.6f * unit, cy + 1.2f * unit, 2.8f * unit, paint)
        canvas.drawCircle(cx, cy - 1.4f * unit, 3.8f * unit, paint)
        canvas.drawCircle(cx + 3.8f * unit, cy + 1.0f * unit, 3.0f * unit, paint)
        canvas.drawRoundRect(RectF(cx - 5.4f * unit, cy + 0.6f * unit, cx + 5.8f * unit, cy + 4.0f * unit), 1.6f * unit, 1.6f * unit, paint)
    }

    /** The small phone: a dark disc with a white handset outline. */
    private fun drawPhone(canvas: Canvas, paint: Paint, cx: Float, cy: Float, unit: Float) {
        paint.style = Paint.Style.FILL
        paint.color = SCRIM
        canvas.drawCircle(cx, cy, 11 * unit, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.2f * unit
        paint.color = Color.WHITE
        canvas.drawRoundRect(RectF(cx - 4.2f * unit, cy - 6.6f * unit, cx + 4.2f * unit, cy + 6.6f * unit), 1.6f * unit, 1.6f * unit, paint)
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy + 4.0f * unit, 1.1f * unit, paint)
    }

    /** The "!" of a thumbnail that does not open: a light disc with the bar and the dot knocked out of it. */
    private fun drawBang(canvas: Canvas, paint: Paint, cx: Float, cy: Float, unit: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawCircle(cx, cy, 11 * unit, paint)
        paint.color = 0xFF202020.toInt()
        canvas.drawRoundRect(RectF(cx - 2f * unit, cy - 6.2f * unit, cx + 2f * unit, cy + 1.8f * unit), unit, unit, paint)
        canvas.drawCircle(cx, cy + 5.6f * unit, 2.2f * unit, paint)
    }

    /** "+2" in a dark pill at the bottom end: the bucket holds older copies of this file. */
    private fun drawOlder(canvas: Canvas, paint: Paint, text: String, w: Int, h: Int, unit: Float) {
        paint.style = Paint.Style.FILL
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textSize = 13 * unit
        val textW = paint.measureText(text)
        val pillH = 20 * unit
        val pillW = textW + 12 * unit
        val right = w - 7 * unit
        val bottom = h - 7 * unit
        paint.color = SCRIM
        canvas.drawRoundRect(RectF(right - pillW, bottom - pillH, right, bottom), pillH / 2, pillH / 2, paint)
        paint.color = Color.WHITE
        canvas.drawText(text, right - pillW + 6 * unit, bottom - pillH / 2 + 4.6f * unit, paint)
    }
}

/** The pure rules of a cloud tile, tested without Android. */
object CloudThumbs {
    const val MARK_PHONE = 1
    const val MARK_LOST = 2

    /** A tile of the Photos grid whose photo is only in the bucket. */
    const val MARK_CLOUD = 4

    private const val PLACEHOLDER_PX = 128

    /**
     * Whether a tile made of [result] may stay in the loader's memory: not the placeholder of "not now" ([ThumbResult.Unavailable]: offline, mobile
     * data not allowed, the screen left while it was asked), which would stand for the picture for the rest of the visit. The others are the answer.
     */
    fun keep(result: ThumbResult): Boolean = result !is ThumbResult.Unavailable

    /**
     * Whether "not now" means the picture is not saved on this phone while the bucket cannot be read (offline, mobile data not allowed, the bucket
     * does not answer): the calm "not saved" tile, not the plain placeholder. A saved one would have opened with no request.
     */
    fun notSaved(result: ThumbResult): Boolean = result is ThumbResult.Unavailable && result.why in NOT_SAVED

    private val NOT_SAVED = setOf(OpenWhy.OFFLINE, OpenWhy.NEEDS_METERED, OpenWhy.UNREACHABLE)

    /** Requests to the bucket at once: 4 on an unmetered network, 2 on mobile data once the user allowed it. */
    fun lanes(allowMetered: Boolean): Int = if (allowMetered) 2 else 4

    /** The marks of a row: on this phone, and lost in the bucket (a lost item is not shown as on the phone: its mark says what is wrong). */
    fun marksOf(onPhone: Boolean, lost: Boolean): Int = (if (lost) MARK_LOST else 0) or (if (onPhone && !lost) MARK_PHONE else 0)

    /** The placeholder is a few pixels of paper with a glyph on it, scaled up by the tile: never bigger than the picture would be. */
    fun placeholderPx(sizePx: Int): Int = min(PLACEHOLDER_PX, max(sizePx, 1))

    /**
     * What a request gets of the picture [made]: a sharp request, [made]; a private one only what [blur] makes of it, nothing when that fails. The sharp
     * picture of a private request is never returned, whatever the blur does.
     */
    fun <T : Any> finished(isPrivate: Boolean, made: T?, blur: (T) -> T?): T? = if (isPrivate) made?.let(blur) else made

    /** The factor that brings [longSide] down to [target]; never above 1 (a small picture is not enlarged). */
    fun scale(longSide: Int, target: Int): Float = if (longSide <= target || longSide <= 0) 1f else target.toFloat() / longSide

    /**
     * What the bucket says for [thumb], or null when nothing is asked: a row with no thumbnail is the placeholder at once (no lane, no request), and
     * while the screen is off ([awake] false, checked once the lane is had) nothing is fetched. A waiting or running request that is cancelled (the tile
     * scrolled away) gives up its lane. Mobile data: the loader's rule ([allowMetered], the visit's tap) or this picture's own ([CloudThumb.meteredOk]).
     */
    suspend fun fetch(thumb: CloudThumb, gate: LaneGate, awake: () -> Boolean, source: ThumbSource, allowMetered: Boolean): ThumbResult? {
        if (!thumb.hasThumb) return ThumbResult.None
        return gate.run { if (awake()) source.jpeg(thumb.id, allowMetered || thumb.meteredOk) else null }
    }

    /**
     * What a tile is made of: the phone's own file when the phone has it ([ThumbSource.onPhone]: no lane, no request), else [fetch]. A row the list
     * marks on this phone asks the phone; one the list does not know about yet ([CloudThumb.phone] null: the session's look at the phone is still
     * running) asks it too, waiting at most [waitMs] for that look, and goes to the bucket only after; a row known not to be on it asks nothing of
     * the phone. Nothing is asked while the screen is off.
     */
    suspend fun answer(thumb: CloudThumb, gate: LaneGate, awake: () -> Boolean, source: ThumbSource, allowMetered: Boolean, waitMs: Long = MARKS_WAIT_MS): TileAnswer? {
        if (thumb.phone != false && awake()) {
            val uri = if (thumb.phone == true) source.onPhone(thumb.id) else withTimeoutOrNull(waitMs) { source.onPhone(thumb.id) }
            uri?.let { return TileAnswer.Phone(it) }
        }
        return fetch(thumb, gate, awake, source, allowMetered)?.let { TileAnswer.Bucket(it) }
    }

    /** How long a tile whose row is not known yet waits for the session's look at the phone before it asks the bucket. */
    const val MARKS_WAIT_MS = 3_000L

    /** Whether row [i] of [rows] is on this phone: null while the list does not know yet ([MarksPending]). */
    fun phoneOf(rows: LibraryRows, i: Int): Boolean? = if (rows is MarksPending) null else rows.onPhone(i)

    /** What [block] makes of the phone's own file, or null when that fails in any way but a cancel (the tile then goes on to the bucket, or its calm tile). */
    suspend fun <T : Any> guarded(block: suspend () -> T?): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("CloudThumb", "guarded: the phone's file gave no picture, ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.w("CloudThumb", "guarded: out of memory reading the phone's file")
        null
    }
}

/** What a tile is made of: the phone's own file ([uri], a content address) or what the bucket's side answered. */
sealed interface TileAnswer {
    data class Phone(val uri: String) : TileAnswer

    data class Bucket(val result: ThumbResult) : TileAnswer
}

/**
 * The loader the cloud tiles draw with: its own bounded memory cache (24 MB), no disk cache, shut down with the screen, or with the visit when
 * the visit keeps it ([kept]: the library's tiles, so a return from the viewer finds their pictures). It is made again when mobile data is allowed
 * (fewer lanes) and when [epoch] changes (the network came back: a placeholder drawn for "not now" must not stand in the cache).
 * [awake] says whether the screen is on: nothing is fetched while it is not.
 */
@Composable
fun rememberCloudImageLoader(thumbs: ThumbSource, allowMetered: Boolean, epoch: Int, kept: KeptLoader<Any, ImageLoader>? = null, awake: () -> Boolean): ImageLoader {
    val context = LocalContext.current.applicationContext
    val awakeNow by rememberUpdatedState(awake)
    val loader = remember(context, thumbs, allowMetered, epoch, kept) {
        // A kept loader outlives this screen: it asks the screen that draws with it now, and is not on when there is none.
        val isAwake: () -> Boolean = if (kept == null) ({ awakeNow() }) else ({ kept.awake() })
        val make = {
            ImageLoader.Builder(context)
                .components {
                    add(CloudThumbKeyer())
                    add(CloudThumbFetcher.Factory(thumbs, allowMetered, LaneGate(CloudThumbs.lanes(allowMetered)), isAwake, phoneThumbs(context)))
                }
                .memoryCache { MemoryCache.Builder().maxSizeBytes(MEMORY_BYTES).build() }
                .diskCache(null)
                .build()
        }
        if (kept == null) make() else kept.of(Triple(thumbs, allowMetered, epoch), make)
    }
    if (kept != null) {
        DisposableEffect(kept) {
            kept.awake = { awakeNow() }
            onDispose { kept.awake = { false } }
        }
    }
    DisposableEffect(loader) { onDispose { if (kept == null) loader.shutdown() } }
    return loader
}

/**
 * The loader of one visit's tiles, kept by the visit and not by the screen: the library screen is made again after a trip to the viewer, and a
 * loader of its own came back empty, so every tile on screen was opened from the saved copies, or fetched from the bucket, once more. One loader
 * for one [K] (the source, mobile data, the turn): another key shuts the old one down and makes a new one, as the screen's own did. Main thread.
 */
class KeptLoader<K : Any, L : Any>(private val shut: (L) -> Unit) {
    private var kept: Pair<K, L>? = null

    /** Whether the screen that draws with the loader is on. The loader outlives that screen, so it asks through here; no screen: not on. */
    @Volatile var awake: () -> Boolean = { false }

    fun of(key: K, make: () -> L): L {
        kept?.let { (k, loader) -> if (k == key) return loader else shut(loader) }
        return make().also { kept = key to it }
    }

    /** The visit is over: the loader's threads and its pictures go. */
    fun end() {
        kept?.let { shut(it.second) }
        kept = null
        awake = { false }
    }
}

private const val MEMORY_BYTES = 24L * 1024 * 1024

/** The phone's own thumbnail of a library file (Android's, from its content address), off the main thread; null when it cannot be read now. */
private fun phoneThumbs(app: android.content.Context): suspend (String, Int) -> Bitmap? = { uri, px ->
    withContext(Dispatchers.IO) {
        try {
            val made = app.contentResolver.loadThumbnail(Uri.parse(uri), Size(px, px), null)
            // The marks and the blur draw on it: a picture in the GPU's memory is copied into software memory first.
            if (made.config == Bitmap.Config.HARDWARE) made.copy(Bitmap.Config.ARGB_8888, false) else made
        } catch (e: java.io.IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/** How many times this screen came back after a stop (0 until the first): the [CloudThumb.wake] of its tiles. */
@Composable
fun rememberReturns(): Int {
    var stopped by remember { mutableStateOf(false) }
    var returns by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { stopped = true }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (stopped) {
            stopped = false
            returns++
        }
    }
    return returns
}
