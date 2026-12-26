package com.markfoundry.gallery.ml.cutout

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.BundledOrDownloaded
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelLoadException
import com.markfoundry.gallery.ml.ModelRuntime
import java.nio.FloatBuffer

/** The cut-out model on this phone: the file the user downloaded through the model catalogue, nothing bundled. */
object CutoutModels {
    fun source(context: Context): CutoutModelSource =
        CutoutModelSource(ModelCatalog.CUTOUT, BundledOrDownloaded(ModelRuntime.get(context).store) { null })
}

/** A [PixelSource] over a software bitmap. `getPixels` hands back straight (not premultiplied) ARGB. */
class BitmapPixelSource(private val bitmap: Bitmap) : PixelSource {
    override val width: Int get() = bitmap.width
    override val height: Int get() = bitmap.height

    override fun readRows(firstRow: Int, rows: Int, into: IntArray) {
        bitmap.getPixels(into, 0, width, 0, firstRow, width, rows)
    }

    override fun readRect(x: Int, y: Int, w: Int, h: Int, into: IntArray) {
        bitmap.getPixels(into, 0, w, x, y, w, h)
    }
}

/** Decodes a photo for the cut-out: a software ARGB_8888 bitmap in sRGB, at most the size asked for, never an animation. */
object CutoutDecoder {
    /** At most [maxPixels] pixels, or with [longSide] at most that long along its longer side (that one wins when both are given). */
    fun decode(context: Context, item: MediaItem, maxPixels: Int = CutoutSizing.MAX_OUTPUT_PIXELS, longSide: Int? = null): Bitmap {
        var animated = false
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, item.uri)) { decoder, info, _ ->
                if (info.isAnimated) {
                    // Refused below; do not spend time decoding a frame nobody will see.
                    animated = true
                    decoder.setTargetSize(1, 1)
                    return@decodeBitmap
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                // PNG has no colour management most apps honour: hand it sRGB, so a P3 photo does not come out dull or wrong.
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                val w = info.size.width
                val h = info.size.height
                val target = if (longSide != null) CutoutSizing.fitLongSide(w, h, longSide) else CutoutSizing.fit(w, h, maxPixels)
                if (target.width != w || target.height != h) decoder.setTargetSize(target.width, target.height)
            }
        } catch (e: Exception) {
            if (animated) throw AnimatedPictureException()
            throw e
        }
        if (animated) {
            bitmap.recycle()
            throw AnimatedPictureException()
        }
        return bitmap
    }
}

/**
 * U-2-Net small on ONNX Runtime (CPU). The file is the one the user downloaded ([CutoutModels]), checked against its pin
 * first; the session is opened from those bytes and closed with [close]. Only the first output is asked for: it is the
 * network's fused answer (`d0` in the paper), the one rembg uses. UNVERIFIED on a real photo (docs/CUTOUT.md).
 */
class OrtMatteModel private constructor(private val env: OrtEnvironment, private val session: OrtSession) : MatteModel, AutoCloseable {
    private val inputName = session.inputNames.first()
    private val outputName = session.outputNames.first()

    /** Names and shapes as the file declares them, for the logs. */
    fun describe(): String = "input $inputName, outputs ${session.outputNames.joinToString()}"

    override fun predict(input: FloatArray): FloatArray {
        val size = CutoutSizing.MODEL_SIZE.toLong()
        try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, size, size)).use { tensor ->
                session.run(mapOf(inputName to tensor), setOf(outputName)).use { result ->
                    val out = result.get(outputName).orElse(null) as? OnnxTensor ?: throw ModelLoadException("ONNX: no $outputName")
                    val buffer = out.floatBuffer ?: throw ModelLoadException("ONNX: $outputName is not float")
                    return FloatArray(buffer.remaining()).also { buffer.get(it) }
                }
            }
        } catch (e: OrtException) {
            throw ModelLoadException("ONNX: ${e.message}", e)
        }
    }

    override fun close() {
        try {
            session.close()
        } catch (_: OrtException) {
            // Nothing useful to do when closing fails.
        }
    }

    companion object {
        /** Throws [ModelLoadException] for a missing, changed or unloadable model; never anything else. */
        fun open(context: Context, threads: Int = THREADS): OrtMatteModel {
            val bytes = CutoutModels.source(context).bytes()
            try {
                val env = OrtEnvironment.getEnvironment()
                val session = OrtSession.SessionOptions().use { options ->
                    options.setIntraOpNumThreads(threads)
                    options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                    env.createSession(bytes, options)
                }
                return OrtMatteModel(env, session)
            } catch (e: OrtException) {
                throw ModelLoadException("ONNX: could not load the cut-out model: ${e.message}", e)
            } catch (e: LinkageError) {
                throw ModelLoadException("ONNX: the runtime is not available on this phone", e)
            }
        }

        private val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
    }
}
