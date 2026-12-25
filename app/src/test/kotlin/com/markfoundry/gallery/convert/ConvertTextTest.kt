package com.markfoundry.gallery.convert

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ConvertTextTest {
    private val en = Locale.UK

    @Test
    fun progressLine() {
        assertEquals("Converted 120 of 1,508, 310 MB smaller so far", ConvertText.progress(120, 1508, 310_000_000, en))
        assertEquals("Converted 0 of 3", ConvertText.progress(0, 3, 0, en))
    }

    @Test
    fun skippedReasonsMostFirst() {
        val counts = mapOf(SkipReason.ULTRA_HDR to 6, SkipReason.MOTION_PHOTO to 14, SkipReason.PORTRAIT to 6, SkipReason.ALREADY_SMALL to 2)
        assertEquals("14 Motion Photos, 6 Portraits, 6 Ultra HDR photos, 2 already small", ConvertText.reasons(counts))
        assertEquals("", ConvertText.reasons(emptyMap()))
    }

    @Test
    fun finalSummarySaysWhenTheSpaceComesBack() {
        val counts = mapOf(SkipReason.MOTION_PHOTO to 14, SkipReason.ULTRA_HDR to 14)
        assertEquals(
            "2.4 GB smaller once Trash empties. 1,480 converted, 28 skipped: 14 Motion Photos, 14 Ultra HDR photos.",
            ConvertText.summary(converted = 1480, savedBytes = 2_400_000_000, skipped = counts, failed = 0, locale = en),
        )
        assertEquals(
            "12 MB smaller once Trash empties. 3 converted, 1 couldn't be converted.",
            ConvertText.summary(converted = 3, savedBytes = 12_000_000, skipped = emptyMap(), failed = 1, locale = en),
        )
        assertEquals("Nothing was converted.", ConvertText.summary(0, 0, emptyMap(), 0, en))
    }

    @Test
    fun theEstimateLine() {
        assertEquals("About 3.4 GB", ConvertText.estimate(3_400_000_000, en))
        assertEquals("About 820 MB", ConvertText.estimate(820_000_000, en))
        assertEquals("1,508 JPGs, 6.6 GB", ConvertText.eligible(1508, 6_600_000_000, en))
        assertEquals("1 JPG, 4 MB", ConvertText.eligible(1, 4_000_000, en))
    }
}
