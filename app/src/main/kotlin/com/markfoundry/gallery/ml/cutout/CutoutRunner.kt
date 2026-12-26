package com.markfoundry.gallery.ml.cutout

import android.content.Context
import android.graphics.Bitmap
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Perf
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

    fun key(item: MediaItem) = SubjectKey(item.id, item.modifiedSec, item.sizeBytes)

    /** The photo at screen size (at most [CutoutSizing.PREVIEW_MAX_SIDE] long), shown while the subject is being found. */
    fun decodePreview(context: Context, item: MediaItem): Bitmap {
        var bitmap: Bitmap? = null
        val ms = measureTimeMillis { bitmap = CutoutDecoder.decode(context, item, longSide = CutoutSizing.PREVIEW_MAX_SIDE) }
        Log.i(TAG, "decodePreview: id=${item.id} ${bitmap?.width}x${bitmap?.height} in $ms ms")
        return bitmap!!
    }

    private fun engine(context: Context) = SubjectEngine(CutoutModelSession.model(context))

    /** Pass 1 for [item] (whose [preview] was decoded): from the cache, else the model (opened if it was closed). */
    fun findSubject(context: Context, item: MediaItem, preview: Bitmap, cancelled: () -> Boolean, onStage: (CutoutStage) -> Unit = {}): CutoutResult {
        val key = key(item)
        cache.pass1(key)?.let {
            Log.i(TAG, "findSubject: id=${item.id} from the cache")
            return it
        }
        var result: CutoutResult? = null
        val ran = measureTimeMillis { result = engine(context).matte(BitmapPixelSource(preview), cancelled, onStage) }
        Log.i(TAG, "findSubject: id=${item.id} ${preview.width}x${preview.height} in $ran ms, peak=${result?.peak}, coverage=${result?.coverage}")
        cache.putPass1(key, result!!)
        return result!!
    }

    /** The part of [pass1] under [press] (or the biggest one), or null when the press found none. Needs no model. */
    fun choose(pass1: CutoutResult, press: PressPoint?): Int? = SubjectEngine { throw IllegalStateException("choose needs no model") }.choose(pass1, press)

    /** Part [label] of [pass1] as a subject of its own (pass 2 on a crop of [preview] when it is worth it): from the cache, else the model. */
    fun subject(context: Context, item: MediaItem, pass1: CutoutResult, label: Int, preview: Bitmap, cancelled: () -> Boolean): CutoutResult {
        val key = key(item)
        cache.subject(key, label)?.let {
            Log.i(TAG, "subject: id=${item.id} part=$label from the cache")
            return it
        }
        var result: CutoutResult? = null
        val ran = measureTimeMillis { result = engine(context).subject(pass1, label, BitmapPixelSource(preview), cancelled) }
        Log.i(TAG, "subject: id=${item.id} part=$label in $ran ms, layers=${result?.layers?.size}")
        cache.putSubject(key, label, result!!)
        return result!!
    }

    /** Every part that is not a speck, with its pockets closed: what the Cut out screen shows without a pick. */
    fun whole(pass1: CutoutResult): CutoutResult = SubjectEngine { throw IllegalStateException("whole needs no model") }.whole(pass1)
}
