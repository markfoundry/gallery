package com.markfoundry.gallery.ml.smart

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Every Smart search constant that decides what a search returns or how a scan runs, in one place. The thresholds were
 * set from the emulator runs in docs/SMART-SEARCH.md ("Tuning"): synthetic drawings and the emulator's sample photos,
 * never a real library. Change them here and the tests that pin them on purpose.
 */
object SmartTuning {
    /**
     * A photo is a result when its cosine to the query is at least the best photo's minus [DELTA], and never below
     * [FLOOR]. Measured with this int8 model: queries that matched scored 0.26 to 0.32 at the top, queries with nothing
     * to find ("bike" over app icons, "juice", "christmas") topped out at 0.21 to 0.23. [FLOOR] sits between the two so
     * a query with no real match lists nothing; [DELTA] keeps only the cluster near the best match when there is one.
     */
    const val FLOOR = 0.25f
    const val DELTA = 0.06f

    /**
     * The floor instead of [FLOOR] for a query with no word CLIP's vocabulary holds whole ([ClipTokenizer.knowsAWord]):
     * typed gibberish reached 0.26 on the emulator ("qwzx vbnm" over synthetic noise and over an app icon).
     */
    const val FLOOR_UNKNOWN_WORDS = 0.27f

    /** At most this many results. */
    const val MAX_RESULTS = 300

    /** The prompt CLIP was evaluated with; the query is encoded with it and as typed, and the two are averaged. */
    const val PROMPT = "a photo of %s"

    /** The text model stays loaded this long after the last search, then its memory is given back. */
    const val TEXT_SESSION_KEEP_MS = 45_000L

    /** Photos per scan step: each step is written to the index before the next starts (the resume point). */
    const val BATCH = 8

    /**
     * Images per model run. One: the model quantises activations over the whole run, so batching made each vector depend
     * on its neighbours (cosine 0.988 to the single-image vector) for only 20% more speed on the emulator.
     */
    const val MODEL_BATCH = 1

    /** ONNX Runtime threads for a search the user typed (emulator, 4 cores: 2 threads 43 images/s, 4 threads 46, 6 threads 32). */
    const val THREADS = 4

    /**
     * Threads for the scan, which nobody waits for: 2 (7% slower than 4 on the emulator, half the peak CPU). The vectors are
     * the same (docs/EFFICIENCY.md); ONNX Runtime splits work across rows and channels, never inside a reduction.
     */
    const val SCAN_THREADS = 2

    /**
     * The image model is closed when a pass that waits in the process has been paused this long (checked at the start of each
     * pause round, 5, 10, 20, 40 s, so in practice at about 75 s), and opened again when it goes on. An automatic pass does
     * not wait: it ends at once and the model is closed with it.
     */
    const val MODEL_IDLE_MS = 45_000L

    /** A model opened less than this long ago is not closed for a memory blip: no close and reopen of ~100 MB every few seconds. */
    const val MODEL_MIN_OPEN_MS = 60_000L

    /** A photo that could not be read is tried again after this long (or at once when its file changes). */
    const val RETRY_UNREADABLE_MS = 30L * 24 * 60 * 60 * 1000

    /**
     * The first-scan estimate on the Smart search page, in photos a second. Passes are paced (perf/ScanBudget: 0.4 core
     * for an automatic pass, 0.8 for "Scan now"), so the unthrottled 40 photos a second of docs/SMART-SEARCH.md no longer
     * applies. [SCAN_RATE_FAST] is "Scan now" on the emulator (10.9 a second measured at 0.4 core, doubled for 0.8:
     * UNVERIFIED); [SCAN_RATE_SLOW] allows for a phone that has to make most thumbnails first, a guess only a real phone
     * can confirm (docs/EFFICIENCY.md).
     */
    const val SCAN_RATE_SLOW = 3f
    const val SCAN_RATE_FAST = 20f

    /** Typed text shorter than this is never sent to the model. */
    const val MIN_QUERY_CHARS = 2
}

/** One search result: a photo and its cosine to the query. */
data class SmartHit(val id: Long, val score: Float)

object SmartVectors {
    const val DIM = 512

    /** [v] scaled to length 1, or null when it has no direction (all zero, or not finite). */
    fun normalized(v: FloatArray): FloatArray? {
        var s = 0.0
        for (x in v) s += x.toDouble() * x
        val n = sqrt(s)
        if (n == 0.0 || !n.isFinite()) return null
        return FloatArray(v.size) { (v[it] / n).toFloat() }
    }

    fun norm(v: FloatArray): Float {
        var s = 0.0
        for (x in v) s += x.toDouble() * x
        return sqrt(s).toFloat()
    }

    fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    /**
     * CLIP prompt ensembling: each text embedding normalised, the mean taken, normalised again (as in the CLIP paper's
     * zero-shot ensembles). Null when nothing is left.
     */
    fun ensemble(vararg embeddings: FloatArray): FloatArray? {
        val units = embeddings.mapNotNull { normalized(it) }
        if (units.isEmpty()) return null
        val mean = FloatArray(units[0].size)
        for (u in units) for (i in mean.indices) mean[i] += u[i] / units.size
        return normalized(mean)
    }

    /**
     * A unit vector in int8 with one scale: q = round(v / step), step = max|v| / 127, and [Quantized.scale] = 1 / |q| so
     * that `scale * q` is again exactly unit length (a dot product with it is the cosine to the stored direction).
     */
    class Quantized(val scale: Float, val values: ByteArray)

    fun quantize(unit: FloatArray): Quantized {
        var max = 0f
        for (x in unit) max = maxOf(max, abs(x))
        val out = ByteArray(unit.size)
        if (max == 0f) return Quantized(0f, out)
        val step = max / 127f
        var s = 0.0
        for (i in unit.indices) {
            val q = (unit[i] / step).roundToInt().coerceIn(-127, 127)
            out[i] = q.toByte()
            s += q.toDouble() * q
        }
        return Quantized((1.0 / sqrt(s)).toFloat(), out)
    }

    fun dequantize(q: Quantized): FloatArray = FloatArray(q.values.size) { q.values[it] * q.scale }

    /**
     * Which of the best-first [ranked] hits to show: at most [max], each at least `best - delta` and at least [floor].
     * Empty when even the best is under the floor.
     */
    fun select(ranked: List<SmartHit>, floor: Float = SmartTuning.FLOOR, delta: Float = SmartTuning.DELTA, max: Int = SmartTuning.MAX_RESULTS): List<SmartHit> {
        val best = ranked.firstOrNull()?.score ?: return emptyList()
        val cut = maxOf(best - delta, floor)
        return ranked.asSequence().take(max).takeWhile { it.score >= cut }.toList()
    }
}

/**
 * The [capacity] highest scores seen, as a min-heap on two parallel arrays (no boxing per photo): [offer] is O(log k)
 * only for a score that beats the current k-th. [sorted] gives them best first, ties by lower id first.
 */
class TopK(private val capacity: Int) {
    private val scores = FloatArray(capacity)
    private val ids = LongArray(capacity)
    var size = 0
        private set

    /** The score a new one must beat once full. */
    val threshold: Float get() = if (size < capacity) Float.NEGATIVE_INFINITY else scores[0]

    fun offer(id: Long, score: Float) {
        if (capacity == 0 || score.isNaN()) return
        if (size < capacity) {
            scores[size] = score
            ids[size] = id
            up(size++)
        } else if (score > scores[0]) {
            scores[0] = score
            ids[0] = id
            down(0)
        }
    }

    fun addAll(other: TopK) {
        for (i in 0 until other.size) offer(other.ids[i], other.scores[i])
    }

    fun sorted(): List<SmartHit> = (0 until size).map { SmartHit(ids[it], scores[it]) }
        .sortedWith(compareByDescending<SmartHit> { it.score }.thenBy { it.id })

    private fun less(a: Int, b: Int) = scores[a] < scores[b] || (scores[a] == scores[b] && ids[a] > ids[b])

    private fun swap(a: Int, b: Int) {
        val s = scores[a]; scores[a] = scores[b]; scores[b] = s
        val i = ids[a]; ids[a] = ids[b]; ids[b] = i
    }

    private fun up(start: Int) {
        var i = start
        while (i > 0) {
            val p = (i - 1) / 2
            if (!less(i, p)) return
            swap(i, p)
            i = p
        }
    }

    private fun down(start: Int) {
        var i = start
        while (true) {
            val l = 2 * i + 1
            val r = l + 1
            var m = i
            if (l < size && less(l, m)) m = l
            if (r < size && less(r, m)) m = r
            if (m == i) return
            swap(i, m)
            i = m
        }
    }
}
