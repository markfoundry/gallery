package com.markfoundry.gallery.ui.settings

import com.markfoundry.gallery.SourceScan
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentWidthsTest {
    @Test
    fun labelsThatFitTheirEqualShareKeepTheEqualShares() {
        // "System | Light | Dark" on a 900 px track: each needs less than 300.
        assertNull(SegmentWidths.fixed(listOf(240, 180, 162), 900))
        assertNull(SegmentWidths.fixed(listOf(300, 300, 300), 900))
    }

    @Test
    fun oneLongLabelNextToShortOnesTakesTheSpareWidthAndFillsTheTrack() {
        // "Dark | Light | Match phone theme" at density 3: 162, 180 and 456 px need 798 of 888; the long one does not fit 888 / 3 = 296.
        val natural = listOf(162, 180, 456)
        val w = SegmentWidths.fixed(natural, 888)
        assertNotNull(w)
        assertEquals(888, w!!.sum())
        natural.forEachIndexed { i, n -> assertTrue("segment $i keeps at least its label", w[i] >= n) }
        // The spare (90 px) is shared equally: 30 each.
        assertEquals(listOf(192, 210, 486), w)
    }

    @Test
    fun aSpareThatDoesNotDivideEvenlyIsStillSharedOutToTheLastPixel() {
        val natural = listOf(160, 181, 455)
        for (available in 796..812) {
            val w = SegmentWidths.fixed(natural, available) ?: continue
            assertEquals("available $available", available, w.sum())
            natural.forEachIndexed { i, n -> assertTrue(w[i] >= n) }
            assertTrue("no segment gets more than one pixel over an equal part", w.zip(natural).map { it.first - it.second }.let { extra -> extra.max() - extra.min() <= 1 })
        }
    }

    @Test
    fun labelsThatDoNotFitSideBySideScrollAsBefore() {
        assertNull(SegmentWidths.fixed(listOf(360, 390, 450, 270), 900))
        assertNull(SegmentWidths.fixed(listOf(180, 180, 600), 900))
    }

    @Test
    fun noLabelsMeansNoPlan() {
        assertNull(SegmentWidths.fixed(emptyList(), 900))
    }

    @Test
    fun theRoundedPaddingOfEachSideIsCountedSoTheLabelNeverEndsOnePixelShort() {
        // 12 dp is 31.5 px at density 2.625. A box rounds each side on its own, to 32, so both sides take 64 px, not 63: a label measured
        // at 400 px and given 400 + 63 would have a 399 px box and wrap ("Match phone theme" showed as "Match phone").
        assertEquals(64, SegmentWidths.paddingPx(12f, 2.625f))
        assertEquals(63, (2 * 12f * 2.625f).roundToInt())
        for (density in listOf(1f, 1.5f, 1.75f, 2f, 2.25f, 2.625f, 2.75f, 3f, 3.5f, 3.75f, 4f)) {
            val sidePx = (12f * density).roundToInt()
            val pad = SegmentWidths.paddingPx(12f, density)
            assertEquals("density $density", 2 * sidePx, pad)
            for (text in listOf(131, 252, 397, 401, 455)) {
                val natural = listOf(text, text + 37, text + 91).map { it + pad }
                for (available in listOf(natural.sum(), natural.sum() + 1, natural.sum() + 5, natural.sum() + 40)) {
                    val plan = SegmentWidths.fixed(natural, available) ?: continue
                    plan.forEachIndexed { i, widthPx ->
                        val box = widthPx - 2 * sidePx
                        assertTrue("density $density text ${natural[i] - pad} box $box", box >= natural[i] - pad)
                    }
                }
            }
        }
    }

    @Test
    fun theSegmentTextNeverWrapsAndTheRowCountsTheRoundedPadding() {
        val text = SourceScan.code(File(SourceScan.main, "ui/settings/SettingRows.kt"))
        val row = text.substring(text.indexOf("fun SegmentedChoice("), text.indexOf("internal object SegmentWidths"))
        assertTrue(Regex("""Text\(shown\[i\], style = labelStyle, color = color, maxLines = 1, softWrap = false""").containsMatchIn(row))
        assertTrue(row.contains("SegmentWidths.paddingPx(Spacing.sm.value, density.density)"))
        assertTrue(row.contains("SegmentWidths.fixed(natural, constraints.maxWidth)"))
    }
}
