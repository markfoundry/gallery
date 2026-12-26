package com.markfoundry.gallery.ml.cutout

import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min

/** A picture the engine reads a band of rows at a time (a bitmap on the phone, an array in tests). */
interface PixelSource {
    val width: Int
    val height: Int

    /** Fills [into] with [rows] rows of straight ARGB pixels from row [firstRow] (row-major, [width] per row). */
    fun readRows(firstRow: Int, rows: Int, into: IntArray)

    /**
     * Fills [into] with the [w] x [h] pixels whose top left corner is ([x], [y]) (row-major, [w] per row). The default reads
     * whole rows one at a time; a source that can read a rectangle directly overrides it.
     */
    fun readRect(x: Int, y: Int, w: Int, h: Int, into: IntArray) {
        val row = IntArray(width)
        for (j in 0 until h) {
            readRows(y + j, 1, row)
            System.arraycopy(row, x, into, j * w, w)
        }
    }
}

/** The model: [predict] takes the 3 x 320 x 320 input of [ModelInput] and returns the 320 x 320 answer (first output). */
fun interface MatteModel {
    fun predict(input: FloatArray): FloatArray
}

enum class CutoutStage { PREPARE, MODEL, MATTE }

/** When the answer counts as "there is a subject". Both limits are guesses until the owner's phone runs real photos (docs/CUTOUT.md). */
object CutoutVerdict {
    /** The model's strongest response must reach this (its output is a probability), else nothing stood out. */
    const val MIN_PEAK = 0.1f

    /** The subject must take at least this share of the picture. */
    const val MIN_COVERAGE = 0.005f

    fun hasSubject(peak: Float, coverage: Float): Boolean = peak >= MIN_PEAK && coverage >= MIN_COVERAGE
}

/** One layer of a picked subject's matte: [matte] (0 to 1, 320 x 320) laid over the part of the photo given as fractions of its width and height. */
class MatteLayer(val left: Float, val top: Float, val right: Float, val bottom: Float, val matte: FloatArray)

/**
 * What the model saw: [matte] is its answer stretched to 0 to 1 at the model's own 320 x 320, so a matte of any size
 * is one cheap resize away ([alpha]) and the full-size one is only built when a file is written. With [layers] it is a picked
 * subject: the first layer is the pick out of the answer for the whole photo, a second one (pass 2 of the lift) replaces it inside
 * the crop it was made on. The matte itself and its verdict stay those of the photo.
 */
class CutoutResult(
    val width: Int,
    val height: Int,
    val matte: FloatArray,
    val peak: Float,
    val coverage: Float,
    val layers: List<MatteLayer>? = null,
) {
    val hasSubject: Boolean get() = CutoutVerdict.hasSubject(peak, coverage)

    /** The parts of the whole-photo matte (0.5 and over, 4-connected), made once. */
    val labeling: Labeling by lazy { ConnectedComponents.label(SubjectPicker.mask(matte), CutoutSizing.MODEL_SIZE, CutoutSizing.MODEL_SIZE) }

    fun withLayers(layers: List<MatteLayer>): CutoutResult = CutoutResult(width, height, matte, peak, coverage, layers)

    /** The alpha channel at [w] x [h] (0 to 255), before the edge is refined against the photo ([EdgeRefiner]). */
    fun alpha(w: Int = width, h: Int = height, cancelled: () -> Boolean = Matte.NEVER): ByteArray {
        val size = CutoutSizing.MODEL_SIZE
        val layers = layers ?: return Matte.resizeToAlpha(matte, size, size, w, h, cancelled)
        val out = Matte.resizeToAlpha(layers[0].matte, size, size, w, h, cancelled)
        for (i in 1 until layers.size) {
            val layer = layers[i]
            val x0 = Math.round(layer.left * w).coerceIn(0, w - 1)
            val x1 = Math.round(layer.right * w).coerceIn(x0 + 1, w)
            val y0 = Math.round(layer.top * h).coerceIn(0, h - 1)
            val y1 = Math.round(layer.bottom * h).coerceIn(y0 + 1, h)
            val part = Matte.resizeToAlpha(layer.matte, size, size, x1 - x0, y1 - y0, cancelled)
            for (row in 0 until y1 - y0) System.arraycopy(part, row * (x1 - x0), out, (y0 + row) * w + x0, x1 - x0)
        }
        return out
    }
}

/**
 * Finds the subject of a photo: shrinks it to the model's size, runs the model and turns the answer into a [CutoutResult].
 * Checks [cancelled] between the steps (the model call itself cannot be interrupted).
 */
class CutoutEngine(private val model: MatteModel) {
    fun run(source: PixelSource, cancelled: () -> Boolean = { false }, onStage: (CutoutStage) -> Unit = {}): CutoutResult {
        val size = CutoutSizing.MODEL_SIZE
        fun checkNotCancelled() {
            if (cancelled()) throw CancellationException("Cut out cancelled")
        }
        checkNotCancelled()
        onStage(CutoutStage.PREPARE)
        val box = BoxDownsampler(source.width, source.height, size, size)
        val band = max(1, BAND_PIXELS / source.width)
        val rows = IntArray(source.width * min(band, source.height))
        var y = 0
        while (y < source.height) {
            checkNotCancelled()
            val n = min(band, source.height - y)
            source.readRows(y, n, rows)
            box.addRows(y, rows, n)
            y += n
        }
        val input = ModelInput.normalise(box.result(), size)
        checkNotCancelled()
        onStage(CutoutStage.MODEL)
        val raw = model.predict(input)
        check(raw.size == size * size) { "The model answered ${raw.size} numbers, expected $size x $size" }
        checkNotCancelled()
        onStage(CutoutStage.MATTE)
        var peak = 0f
        for (v in raw) if (v > peak) peak = v
        val matte = Matte.minMax(raw)
        return CutoutResult(source.width, source.height, matte, peak, Matte.coverage(matte))
    }

    private companion object {
        /** About a quarter of a million pixels per band: 1 MB of ints, a few milliseconds each. */
        const val BAND_PIXELS = 256 * 1024
    }
}
