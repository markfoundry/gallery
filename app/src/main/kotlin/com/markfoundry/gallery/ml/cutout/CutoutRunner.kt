package com.markfoundry.gallery.ml.cutout

import android.content.Context
import android.graphics.Bitmap
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.data.MediaItem
import kotlin.system.measureTimeMillis

/** The two slow steps of "Cut out subject" on the phone: reading the photo and asking the model. Blocking; call off the main thread. */
object CutoutRunner {
    private const val TAG = "CutoutRunner"

    /** The photo at screen size (at most [CutoutSizing.PREVIEW_MAX_SIDE] long), shown while the subject is being found. */
    fun decodePreview(context: Context, item: MediaItem): Bitmap {
        var bitmap: Bitmap? = null
        val ms = measureTimeMillis { bitmap = CutoutDecoder.decode(context, item, longSide = CutoutSizing.PREVIEW_MAX_SIDE) }
        Log.i(TAG, "decodePreview: id=${item.id} ${bitmap?.width}x${bitmap?.height} in $ms ms")
        return bitmap!!
    }

    /** Opens the model, finds the subject in [preview] and closes the model again (a 4.5 MB file: opening is quick). */
    fun findSubject(context: Context, preview: Bitmap, cancelled: () -> Boolean, onStage: (CutoutStage) -> Unit = {}): CutoutResult {
        var model: OrtMatteModel? = null
        var result: CutoutResult? = null
        val opened = measureTimeMillis { model = OrtMatteModel.open(context) }
        try {
            Log.i(TAG, "findSubject: model opened in $opened ms (${model?.describe()})")
            val ran = measureTimeMillis { result = CutoutEngine(model!!).run(BitmapPixelSource(preview), cancelled, onStage) }
            Log.i(TAG, "findSubject: ${preview.width}x${preview.height} in $ran ms, peak=${result?.peak}, coverage=${result?.coverage}")
        } finally {
            model?.close()
        }
        return result!!
    }
}
