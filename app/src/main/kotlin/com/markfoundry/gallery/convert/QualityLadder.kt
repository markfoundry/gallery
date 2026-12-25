package com.markfoundry.gallery.convert

/**
 * The two qualities the screen offers (plan e). [start] is HeifWriter's quality to try first and [floor] the luma
 * SSIM against the JPG every HEIC must reach: on the emulator's encoder quality 70 was the lowest that kept every
 * test photo at 0.98 or better; "Smaller" accepts 0.96. Other phones' encoders map quality their own way, so
 * [QualityLadder.decide] finds the phone's own value on the estimate's sample photos.
 */
enum class QualityPreset(val start: Int, val floor: Double) { HIGH(70, 0.98), SMALLER(65, 0.96) }

object QualityLadder {
    const val STEP = 5
    const val MAX = 90
    const val RETRY_STEP = 10
    const val MAX_RETRY = 95

    /** A HEIC must be at least this much smaller than its JPG to replace it. */
    const val MAX_RATIO = 0.9

    enum class Check { KEEP_HEIC, RETRY_HIGHER, TOO_LITTLE_GAIN }

    /** At least this share of the sample photos must look the same at the chosen quality (4 of 6): one hard photo must not decide it. */
    private const val REQUIRED_SHARE_NUM = 2
    private const val REQUIRED_SHARE_DEN = 3

    /** How many of [samples] must reach the floor: two thirds, rounded up (4 of 6, 2 of 3, 1 of 1). */
    fun required(samples: Int): Int = (samples * REQUIRED_SHARE_NUM + REQUIRED_SHARE_DEN - 1) / REQUIRED_SHARE_DEN

    /**
     * From [QualityPreset.start] up in steps of [STEP] to [MAX]: the first quality that [isGood] for the samples ([trial]
     * converts them all at a quality): [required] of them reach the floor and enough of them are also smaller. The ladder
     * stops there, or when no sample made a HEIC at all (a higher quality will not change that). See [Decision.of] for what
     * is chosen when no quality gets there.
     */
    fun decide(preset: QualityPreset, trial: (Int) -> List<SampleResult>): Decision {
        val rounds = ArrayList<Round>()
        var q = preset.start
        while (q <= MAX) {
            val results = trial(q)
            rounds += Round(q, results)
            if (results.none { it.madeHeic }) break
            if (isGood(preset, results)) break
            q += STEP
        }
        return Decision.of(preset, rounds)
    }

    /**
     * A quality is good enough to stop at when [required] samples look the same AND [SpaceEstimate.MIN_PASSED] of them
     * are smaller too: small, easy photos reach the floor at the first quality but their HEIC is bigger than the JPG,
     * and the bigger photos may only get smaller from the next quality up.
     */
    fun isGood(preset: QualityPreset, results: List<SampleResult>): Boolean =
        results.count { it.reachedFloor(preset) } >= required(results.size) &&
            results.count { it.passed(preset) } >= minOf(SpaceEstimate.MIN_PASSED, results.size)

    /** One photo's check: good and small enough, worth a second try higher, or not worth replacing. */
    fun judge(preset: QualityPreset, ssim: Double, heicBytes: Long, jpgBytes: Long): Check = when {
        ssim < preset.floor -> Check.RETRY_HIGHER
        heicBytes > jpgBytes * MAX_RATIO -> Check.TOO_LITTLE_GAIN
        else -> Check.KEEP_HEIC
    }

    /** The quality of the one retry, or null when there is no room above [quality]. */
    fun retry(quality: Int): Int? = if (quality >= MAX_RETRY) null else minOf(quality + RETRY_STEP, MAX_RETRY)
}
