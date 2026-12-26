package com.markfoundry.gallery.ml.cutout

import android.content.Context
import android.graphics.Bitmap
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.ui.thumbs.ThumbVersions
import kotlin.system.measureTimeMillis

/**
 * The slow steps of "Cut out subject" and of the lift on the phone: reading the photo and asking the model. Blocking; call off the
 * main thread. The model stays open between calls ([CutoutModelSession]) and the answers are kept for a few photos ([cache]).
 */
object CutoutRunner {
    private const val TAG = "CutoutRunner"

    /** The last few answers, shared by the lift and the Cut out screen. Emptied when the viewer closes, and when memory is short. */
    val cache = SubjectCache()

    init {
        Perf.onShortage(cache::clear)
    }

    fun key(item: MediaItem) = SubjectKey(item.id, item.modifiedSec, item.sizeBytes, ThumbVersions.of(item.uri.toString()))

    /** The photo at screen size (at most [CutoutSizing.PREVIEW_MAX_SIDE] long), shown while the subject is being found. */
    fun decodePreview(context: Context, item: MediaItem): Bitmap {
        var bitmap: Bitmap? = null
        val ms = measureTimeMillis { bitmap = CutoutDecoder.decode(context, item, longSide = CutoutSizing.PREVIEW_MAX_SIDE) }
        Log.i(TAG, "decodePreview: id=${item.id} ${bitmap?.width}x${bitmap?.height} in $ms ms")
        return bitmap!!
    }

    private fun engine(context: Context) = SubjectEngine(CutoutModelSession.model(context))

    /** Pass 1 of [item], when it is kept and made on a picture of the shape the photo has now. */
    fun cachedPass1(item: MediaItem): CutoutResult? =
        cache.pass1(key(item))?.takeIf { CutoutSizing.previewMatches(it.width, it.height, item.width, item.height) }

    /** The cut-out of part [part] of [pass1] (the answer that is kept for [item]), when it is kept. */
    fun cachedSubject(item: MediaItem, part: Int, pass1: CutoutResult): CutoutResult? =
        cache.subject(key(item), part)?.takeIf { cache.pass1(key(item)) === pass1 }

    /** True when pass 1 of [item] is kept (for a photo of this shape: the press looks again at the preview's exact size). */
    fun hasPass1(item: MediaItem): Boolean = cachedPass1(item) != null

    /**
     * Pass 1 for [item] (whose [preview] was decoded): from the cache, else the model (opened if it was closed). **Not kept**:
     * the caller keeps it with [keepPass1] once it has looked again that the page is not covered. A kept answer made on a picture of
     * another size than [preview] (the photo was turned) is not used.
     */
    fun computePass1(context: Context, item: MediaItem, preview: Bitmap, cancelled: () -> Boolean, onStage: (CutoutStage) -> Unit = {}): CutoutResult {
        cache.pass1(key(item), preview.width, preview.height)?.let {
            Log.i(TAG, "findSubject: id=${item.id} from the cache")
            return it
        }
        var result: CutoutResult? = null
        val ran = measureTimeMillis { result = engine(context).matte(BitmapPixelSource(preview), cancelled, onStage) }
        Log.i(TAG, "findSubject: id=${item.id} ${preview.width}x${preview.height} in $ran ms, peak=${result?.peak}, coverage=${result?.coverage}")
        return result!!
    }

    fun keepPass1(item: MediaItem, result: CutoutResult) = cache.putPass1(key(item), result)

    /** [computePass1] and [keepPass1] in one: for the Cut out screen, which shows its photo only while the page is not covered. */
    fun findSubject(context: Context, item: MediaItem, preview: Bitmap, cancelled: () -> Boolean, onStage: (CutoutStage) -> Unit = {}): CutoutResult =
        computePass1(context, item, preview, cancelled, onStage).also { keepPass1(item, it) }

    /** Drops everything kept for [item] (its page was covered, or the photo was trashed, moved or changed). */
    fun forget(item: MediaItem) = cache.forget(item.id)

    /** The photos the model has answers kept for. */
    fun cachedKeys(): List<SubjectKey> = cache.keys()

    /** Drops every answer whose key [keep] refuses. */
    fun retain(keep: (SubjectKey) -> Boolean) = cache.retain(keep)

    /** The part of [pass1] under [press] (or the biggest one), or null when the press found none. Needs no model. */
    fun choose(pass1: CutoutResult, press: PressPoint?): Int? = SubjectEngine { throw IllegalStateException("choose needs no model") }.choose(pass1, press)

    /** Part [part] of [pass1] as a subject of its own (pass 2 on a crop of [preview] when it is worth it): from the cache, else the model. **Not kept**: see [keepSubject]. */
    fun computeSubject(context: Context, item: MediaItem, pass1: CutoutResult, part: Int, preview: Bitmap, cancelled: () -> Boolean): CutoutResult {
        cachedSubject(item, part, pass1)?.let {
            Log.i(TAG, "subject: id=${item.id} part=$part from the cache")
            return it
        }
        var result: CutoutResult? = null
        val ran = measureTimeMillis { result = engine(context).subject(pass1, part, BitmapPixelSource(preview), cancelled) }
        Log.i(TAG, "subject: id=${item.id} part=$part in $ran ms, layers=${result?.layers?.size}")
        return result!!
    }

    fun keepSubject(item: MediaItem, part: Int, result: CutoutResult) = cache.putSubject(key(item), part, result)

    /** [computeSubject] and [keepSubject] in one, for the Cut out screen. */
    fun subject(context: Context, item: MediaItem, pass1: CutoutResult, part: Int, preview: Bitmap, cancelled: () -> Boolean): CutoutResult =
        computeSubject(context, item, pass1, part, preview, cancelled).also { keepSubject(item, part, it) }
}
