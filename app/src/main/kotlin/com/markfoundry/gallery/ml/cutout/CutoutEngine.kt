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

/**
 * What the model saw: [matte] is its answer stretched to 0 to 1 at the model's own 320 x 320, so a matte of any size
 * is one cheap resize away ([alpha]) and the full-size one is only built when a file is written.
 */
class CutoutResult(val width: Int, val height: Int, val matte: FloatArray, val peak: Float, val coverage: Float) {
    val hasSubject: Boolean get() = CutoutVerdict.hasSubject(peak, coverage)

    /** The alpha channel at [w] x [h] (0 to 255). */
    fun alpha(w: Int = width, h: Int = height, cancelled: () -> Boolean = Matte.NEVER): ByteArray =
        Matte.resizeToAlpha(matte, CutoutSizing.MODEL_SIZE, CutoutSizing.MODEL_SIZE, w, h, cancelled)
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
