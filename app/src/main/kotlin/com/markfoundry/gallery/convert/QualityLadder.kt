package com.markfoundry.gallery.convert

/**
 * The two qualities the screen offers (plan e). [start] is HeifWriter's quality to try first and [floor] the luma
 * SSIM against the JPG every HEIC must reach: on the emulator's encoder quality 70 was the lowest that kept every
 * test photo at 0.98 or better; "Smaller" accepts 0.96. Other phones' encoders map quality their own way, so
 * [QualityLadder.choose] finds the phone's own value on the estimate's sample photos.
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

    /**
     * From [QualityPreset.start] up in steps of [STEP] to [MAX]: the first quality at which every sample's SSIM
     * ([trial] gives them for a quality) reaches the floor. Null when none does (the phone's HEIC is not good enough),
     * and when no sample made a HEIC at all (nothing shows this phone can).
     */
    fun choose(preset: QualityPreset, trial: (Int) -> List<Double>): Int? {
        var q = preset.start
        while (q <= MAX) {
            val ssims = trial(q)
            if (ssims.isEmpty()) return null
            if (ssims.all { it >= preset.floor }) return q
            q += STEP
        }
        return null
    }

    /** One photo's check: good and small enough, worth a second try higher, or not worth replacing. */
    fun judge(preset: QualityPreset, ssim: Double, heicBytes: Long, jpgBytes: Long): Check = when {
        ssim < preset.floor -> Check.RETRY_HIGHER
        heicBytes > jpgBytes * MAX_RATIO -> Check.TOO_LITTLE_GAIN
        else -> Check.KEEP_HEIC
    }

    /** The quality of the one retry, or null when there is no room above [quality]. */
    fun retry(quality: Int): Int? = if (quality >= MAX_RETRY) null else minOf(quality + RETRY_STEP, MAX_RETRY)
}
