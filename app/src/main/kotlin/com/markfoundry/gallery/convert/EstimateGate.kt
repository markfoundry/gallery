package com.markfoundry.gallery.convert

import kotlin.math.roundToLong

/**
 * One sample photo converted at one quality for the estimate: its JPG size and, when a HEIC came back that decodes
 * to the right size and colour, the luma SSIM against the JPG and the HEIC's size. Both null: the photo stayed a JPG,
 * and [reason] says why (the file rules, the decode, or the encoder's output not coming back right).
 */
data class SampleResult(val jpgBytes: Long, val ssim: Double? = null, val heicBytes: Long? = null, val label: String = "", val reason: SkipReason? = null) {
    val madeHeic: Boolean get() = ssim != null && heicBytes != null

    /** Looks the same as the JPG to the preset's standard. */
    fun reachedFloor(preset: QualityPreset): Boolean = ssim != null && ssim >= preset.floor

    /** What a run keeps: looks the same AND is at least 10 % smaller ([QualityLadder.judge], without the retry). */
    fun passed(preset: QualityPreset): Boolean =
        reachedFloor(preset) && heicBytes != null && heicBytes <= jpgBytes * QualityLadder.MAX_RATIO
}

/** Every sample at one quality of the ladder. */
data class Round(val quality: Int, val results: List<SampleResult>)

/** Why Convert is on or off, in the order the screen checks them. */
enum class GateVerdict {
    /** Enough samples passed: the run is offered. */
    CAN_RUN,

    /** Samples look the same, but this phone's HEIC is not smaller than the JPG at that quality. */
    NOT_SMALLER,

    /** Too few samples looked the same at any quality up to [QualityLadder.MAX]. */
    TOO_FEW_GOOD,

    /** No sample made a HEIC at all (a broken encoder, or none of the photos could be read). */
    NO_HEIC,

    /** There was nothing to sample. */
    NO_SAMPLES,
}

/**
 * The estimate's answer (HEIC-CONVERT.md, "Why the button is off"). The run's per-photo check (SSIM floor, at least
 * 10 % smaller, one retry higher) decides every photo again at run time and a photo that fails simply stays a JPG,
 * so this gate only answers "does this phone's encoder mostly work": the run is offered when at least
 * [SpaceEstimate.MIN_PASSED] samples pass at the chosen quality, and it says how many photos to expect.
 */
class Decision private constructor(val preset: QualityPreset, val rounds: List<Round>, val chosen: Round?) {
    val quality: Int get() = chosen?.quality ?: preset.start
    val samples: Int get() = chosen?.results?.size ?: 0

    /** Why the samples that made no HEIC stayed JPGs, at the chosen quality. */
    val stayReasons: Map<SkipReason, Int>
        get() = results.filter { !it.madeHeic }.mapNotNull { it.reason }.groupingBy { it }.eachCount()

    /** The size of the smallest sample: photos smaller than this are not like any sample, so no saving is claimed for them. */
    val smallestSample: Long get() = results.minOfOrNull { it.jpgBytes } ?: 0L

    private val results: List<SampleResult> get() = chosen?.results.orEmpty()

    /** Samples that look the same as their JPG at the chosen quality. */
    val reached: Int get() = results.count { it.reachedFloor(preset) }

    /** Samples a run would keep (look the same and are at least 10 % smaller). */
    val passed: Int get() = results.count { it.passed(preset) }

    private val passedResults: List<SampleResult> get() = results.filter { it.passed(preset) }

    /** Bytes of HEIC per byte of JPG over the samples that passed, or null when none did. */
    val ratio: Double?
        get() = passedResults.takeIf { it.isNotEmpty() }?.let { p -> shareOf(p.sumOf { it.heicBytes!! }, p.sumOf { it.jpgBytes }) }

    /** The same over the samples that merely look the same: how big this phone's HEIC is at the quality that matches. */
    val ratioAtFloor: Double?
        get() = results.filter { it.reachedFloor(preset) && it.heicBytes != null }.takeIf { it.isNotEmpty() }
            ?.let { r -> shareOf(r.sumOf { it.heicBytes!! }, r.sumOf { it.jpgBytes }) }

    /** [heic] per [jpg] byte; null when there are no JPG bytes (0 / 0 is NaN, which the Convert text cannot round to a percentage). */
    private fun shareOf(heic: Long, jpg: Long): Double? = if (jpg > 0) heic.toDouble() / jpg else null

    val verdict: GateVerdict
        get() = when {
            chosen == null || samples == 0 -> GateVerdict.NO_SAMPLES
            rounds.none { r -> r.results.any { it.madeHeic } } -> GateVerdict.NO_HEIC
            passed >= minPassed -> GateVerdict.CAN_RUN
            reached >= minPassed -> GateVerdict.NOT_SMALLER
            else -> GateVerdict.TOO_FEW_GOOD
        }

    val canRun: Boolean get() = verdict == GateVerdict.CAN_RUN

    private val minPassed: Int get() = minOf(SpaceEstimate.MIN_PASSED, samples)

    /** How many of [likeSampleCount] photos (those as big as the smallest sample) are expected to convert; bigger libraries round, never past the count. */
    fun expectedCount(likeSampleCount: Int): Int = if (samples == 0) 0 else (likeSampleCount.toLong() * passed / samples.toDouble()).roundToLong().toInt().coerceIn(0, likeSampleCount)

    /** The share of photos a run is expected to convert, as the smallest fraction: 4 of 6 is 2 of 3. */
    fun expectedShare(): Pair<Int, Int> {
        val g = gcd(passed, samples).coerceAtLeast(1)
        return passed / g to samples / g
    }

    private val sampledBytes: Long get() = results.sumOf { it.jpgBytes }

    /** Bytes the photos that convert are expected to free, for [totalBytes] of eligible JPGs. */
    fun savingFor(totalBytes: Long): Long {
        val all = sampledBytes.takeIf { it > 0 } ?: return 0L
        val saved = passedResults.sumOf { it.jpgBytes - it.heicBytes!! }
        return (totalBytes * (saved.toDouble() / all)).roundToLong().coerceAtLeast(0L)
    }

    /** Free space a run must start with: the HEICs of the photos expected to convert (the JPGs keep their space in Trash), and a margin. */
    fun neededFor(totalBytes: Long): Long {
        val all = sampledBytes.takeIf { it > 0 } ?: return SpaceEstimate.FREE_MARGIN
        val heic = passedResults.sumOf { it.heicBytes!! }
        return (totalBytes * (heic.toDouble() / all)).roundToLong() + SpaceEstimate.FREE_MARGIN
    }

    /** One line for `logcat` (tag HeicConvert): the decision and what it rests on. */
    fun logLine(): String = "estimate: decision=$verdict preset=$preset q=$quality passed=$passed/$samples reached=$reached/$samples " +
        "ratio=${ratio?.let { "%.3f".format(it) }} ratioAtFloor=${ratioAtFloor?.let { "%.3f".format(it) }} tried=${rounds.map { it.quality }}"

    companion object {
        /**
         * The lowest quality that [QualityLadder.isGood] (enough samples look the same and enough are smaller); when none
         * is, the round with the most passing samples, then the most that look the same, then the lowest quality.
         */
        fun of(preset: QualityPreset, rounds: List<Round>): Decision {
            val hit = rounds.firstOrNull { QualityLadder.isGood(preset, it.results) }
            val best = hit ?: rounds.maxWithOrNull(
                compareBy<Round>({ r -> r.results.count { it.passed(preset) } }, { r -> r.results.count { it.reachedFloor(preset) } }, { -it.quality }),
            )
            return Decision(preset, rounds, best)
        }

        private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
    }
}
