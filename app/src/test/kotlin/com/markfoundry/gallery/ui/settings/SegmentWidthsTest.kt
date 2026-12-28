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
    fun twoLabelsThatDoNotFitSideBySideStackInsteadOfBeingCutOrScrolled() {
        // "By date | Like on this phone" at font 2.0: 400 and 760 px on a 900 px track (the cut "Like on this p" of the audit).
        val plan = SegmentWidths.plan(listOf(400, 760), 900)
        assertTrue(plan is SegmentPlan.Grid)
        assertEquals(1, (plan as SegmentPlan.Grid).columns)
    }

    @Test
    fun fourLabelsThatDoNotFitOneRowMakeTwoByTwoWhenTwoColumnsFitAndOneColumnWhenNot() {
        // "7 days | 30 days | 90 days | 1 year" at font 2.0: 330 px each on 900 px does not fit a row (1320), but two columns of 450 do.
        val plan = SegmentWidths.plan(listOf(330, 360, 360, 300), 900)
        assertEquals(2, (plan as SegmentPlan.Grid).columns)
        // A label too wide for half the track leaves one column.
        assertEquals(1, (SegmentWidths.plan(listOf(330, 360, 560, 300), 900) as SegmentPlan.Grid).columns)
        // The cell is never narrower than the widest label, except in a one-column cell where the label wraps.
        for (widest in 100..900 step 25) {
            val columns = (SegmentWidths.plan(listOf(widest, 100, 100, 100), 900) as? SegmentPlan.Grid)?.columns ?: continue
            assertTrue("widest $widest, $columns columns", columns == 1 || columns * widest <= 900)
            assertTrue("a grid of $columns columns holds 4 options in whole rows", 4 % columns == 0)
        }
    }

    @Test
    fun threeLabelsNeverMakeARowOfTwoAndARowOfOne() {
        // 3 options that do not fit side by side stack, though two of them would fit a row: 3 does not divide by 2, so no ragged last row.
        assertEquals(1, (SegmentWidths.plan(listOf(400, 400, 400), 900) as SegmentPlan.Grid).columns)
    }

    @Test
    fun labelsThatFitKeepTheirOneRowLayoutAndOnlyMoreThanFourOptionsStillScroll() {
        // Equal shares, and the shared-out spare of one long label: today's layout at font 1.0, unchanged.
        assertEquals(SegmentPlan.Equal, SegmentWidths.plan(listOf(240, 180, 162), 900))
        assertEquals(listOf(192, 210, 486), (SegmentWidths.plan(listOf(162, 180, 456), 888) as SegmentPlan.Shared).widths)
        assertEquals(SegmentPlan.Equal, SegmentWidths.plan(emptyList(), 900))
        // Five or more options that do not fit side by side keep the row that scrolls, with the chosen one brought into view.
        assertEquals(SegmentPlan.Equal, SegmentWidths.plan(listOf(300, 300, 300, 300, 300), 900))
    }

    @Test
    fun aSingleLabelWiderThanTheTrackIsAOneColumnCell() {
        assertEquals(1, (SegmentWidths.plan(listOf(1200), 900) as SegmentPlan.Grid).columns)
    }

    @Test
    fun theSegmentTextIsOneLineUnlessItIsInAOneColumnCellAndTheRowCountsTheRoundedPadding() {
        val text = SourceScan.code(File(SourceScan.main, "ui/settings/SettingRows.kt"))
        val row = text.substring(text.indexOf("fun SegmentedChoice("), text.indexOf("internal sealed interface SegmentPlan"))
        // One line everywhere a label fits; only a one-column cell (the label is wider than the track) lets it wrap, with no limit on the lines (a cut with no ellipsis is never left), and then the cell grows.
        assertTrue(Regex("""maxLines = if \(wrap\) Int.MAX_VALUE else 1,\s*softWrap = wrap,""").containsMatchIn(row))
        assertTrue(row.contains("val wrap = grid != null && grid.columns == 1"))
        assertTrue(row.contains(".heightIn(min = Spacing.touchTarget)"))
        assertTrue(row.contains("SegmentWidths.paddingPx(Spacing.sm.value, density.density)"))
        assertTrue(row.contains("SegmentWidths.plan(natural, trackPx)"))
        // The scroll-into-view of a control that still scrolls stays.
        assertTrue(row.contains("StripLayout.scrollTarget(scroll.value, viewport, chosen.x, chosen.w, scroll.maxValue)"))
    }
}
