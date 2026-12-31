package com.markfoundry.gallery.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.NavLabels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedComponentsTest {
    @Test
    fun toolbarRequestsShowTheNewestAndReplaceInPlace() {
        var stack = emptyList<Pair<Any, String>>()
        stack = stack.withRequest("selection", "a")
        stack = stack.withRequest("trash", "b")
        assertEquals("trash", stack.last().first)
        // The older screen updates its toolbar: it stays underneath.
        stack = stack.withRequest("selection", "a2")
        assertEquals(listOf("selection" to "a2", "trash" to "b"), stack)
        // Clearing one that is not on top removes only that one.
        stack = stack.withoutRequest("selection")
        assertEquals(listOf<Pair<Any, String>>("trash" to "b"), stack)
        assertEquals(stack, stack.withoutRequest("nothing"))
        assertTrue(stack.withoutRequest("trash").isEmpty())
    }

    @Test
    fun barHostStateTracksTheShownToolbar() {
        val host = BarHostState(thresholdPx = 10f)
        assertNull(host.toolbarKey)
        host.setToolbar("selection") {}
        host.setToolbar("viewer") {}
        assertEquals("viewer", host.toolbarKey)
        host.clear("viewer")
        assertEquals("selection", host.toolbarKey)
        host.clear("selection")
        assertNull(host.toolbarKey)
    }

    @Test
    fun scrollHideNeedsAFullThresholdEachWay() {
        val h = ScrollHide(thresholdPx = 24f)
        assertFalse(h.onScroll(-10f))
        assertFalse(h.onScroll(-10f))
        assertTrue(h.onScroll(-10f))
        // Small jitter back up does not bring it back; a full threshold does.
        assertTrue(h.onScroll(5f))
        assertTrue(h.onScroll(-1f))
        assertTrue(h.onScroll(20f))
        assertFalse(h.onScroll(10f))
        // A direction change restarts the count.
        assertFalse(h.onScroll(-20f))
        assertFalse(h.onScroll(5f))
        assertFalse(h.onScroll(-20f))
        assertTrue(h.onScroll(-5f))
        h.reset()
        assertFalse(h.hidden)
        assertFalse(h.onScroll(0f))
    }

    @Test
    fun toolbarsShowAtMostTheirIconsAndOverflowTheRest() {
        fun actions(n: Int) = (1..n).map { ToolbarAction("a$it", Icons.Outlined.Delete, {}) }
        assertEquals(4, splitActions(actions(4), 4).visible.size)
        assertTrue(splitActions(actions(4), 4).overflow.isEmpty())
        val six = splitActions(actions(6), 4)
        assertEquals(listOf("a1", "a2", "a3", "a4"), six.visible.map { it.label })
        assertEquals(listOf("a5", "a6"), six.overflow.map { it.label })
        assertEquals(5, splitActions(actions(7), 5).visible.size)
    }

    @Test
    fun segmentedRowsRoundOnlyTheGroupsEnds() {
        assertEquals(SegmentCorners(20.dp, 20.dp, 20.dp, 20.dp), segmentCorners(0, 1))
        assertEquals(SegmentCorners(20.dp, 20.dp, 5.dp, 5.dp), segmentCorners(0, 3))
        assertEquals(SegmentCorners(5.dp, 5.dp, 5.dp, 5.dp), segmentCorners(1, 3))
        assertEquals(SegmentCorners(5.dp, 5.dp, 20.dp, 20.dp), segmentCorners(2, 3))
    }

    @Test
    fun navLabelsFollowTheSetting() {
        assertTrue(showsLabel(NavLabels.ALWAYS, selected = false))
        assertTrue(showsLabel(NavLabels.SELECTED, selected = true))
        assertFalse(showsLabel(NavLabels.SELECTED, selected = false))
        assertFalse(showsLabel(NavLabels.NEVER, selected = true))
    }

    @Test
    fun tonesUseTheirContainerAndItsOnColour() {
        val light = lightColorScheme()
        val dark = darkColorScheme()
        assertEquals(light.tertiaryContainer to light.onTertiaryContainer, BannerTone.INFO.colors(light))
        assertEquals(light.surfaceContainer to light.onSurface, BannerTone.NEUTRAL.colors(light))
        assertEquals(dark.errorContainer to dark.onErrorContainer, BannerTone.WARNING.colors(dark))
        assertEquals(light.secondaryContainer to light.onSecondaryContainer, WellTone.SECONDARY.colors(light))
        assertEquals(WellTone.SECONDARY, EmptyTone.NEUTRAL.well())
        assertEquals(WellTone.ERROR, EmptyTone.ERROR.well())
        assertEquals(WellTone.TERTIARY, EmptyTone.WORKING.well())
        assertEquals(listOf(40.dp, 72.dp, 112.dp), WellSize.entries.map { it.box })
        assertEquals(listOf(14.dp, 26.dp, 40.dp), WellSize.entries.map { it.corner })
    }

    @Test
    fun bannersKeepAtMostTwoActions() {
        val three = listOf(BannerAction("a") {}, BannerAction("b") {}, BannerAction("c") {})
        assertEquals(listOf("a", "b"), bannerActions(three).map { it.label })
    }

    @Test
    fun aLoneShortActionSitsBesideTheTextAndAnyOtherGoesUnderIt() {
        fun actions(vararg labels: String) = labels.map { BannerAction(it) {} }
        assertTrue(bannerInline(actions("Allow")))
        assertTrue(bannerInline(actions("Open Trash")))
        assertFalse("a long label would squeeze the text", bannerInline(actions("Battery saver settings")))
        assertFalse("two actions share a row under the text", bannerInline(actions("Allow", "Not now")))
        assertFalse(bannerInline(emptyList()))
        assertEquals(10, BANNER_INLINE_MAX)
        // Text over two lines is read from its first line: the icon goes up beside it.
        assertEquals(2, BANNER_CENTRED_LINES)
    }

    @Test
    fun groupHeadingsAreLighterThanButtonLabels() {
        // titleSmall (group headings) and labelLarge (buttons, values) were the same style, so a heading read as a button.
        val type = com.markfoundry.gallery.ui.theme.galleryTypography()
        assertEquals(androidx.compose.ui.text.font.FontWeight(500), type.titleSmall.fontWeight)
        assertEquals(androidx.compose.ui.text.font.FontWeight(600), type.labelLarge.fontWeight)
        assertEquals(type.labelLarge.fontSize, type.titleSmall.fontSize)
    }

    @Test
    fun hapticsRespectTheSwitchAndThrottleFrequentTicks() {
        val done = mutableListOf<HapticFeedbackType>()
        val feedback = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                done += hapticFeedbackType
            }
        }
        var now = 1_000L
        val on = Haptics(enabled = true, feedback = feedback, clock = { now })
        on.perform(HapticFeedbackType.LongPress)
        on.perform(HapticFeedbackType.TextHandleMove)
        now += 20
        on.perform(HapticFeedbackType.TextHandleMove) // within 40 ms: dropped
        now += 25
        on.perform(HapticFeedbackType.TextHandleMove)
        on.perform(HapticFeedbackType.LongPress) // not throttled
        assertEquals(
            listOf(HapticFeedbackType.LongPress, HapticFeedbackType.TextHandleMove, HapticFeedbackType.TextHandleMove, HapticFeedbackType.LongPress),
            done,
        )
        done.clear()
        Haptics(enabled = false, feedback = feedback).perform(HapticFeedbackType.LongPress)
        Haptics.Off.perform(HapticFeedbackType.Confirm)
        assertTrue(done.isEmpty())
    }

    @Test
    fun throttleKeepsTypesApart() {
        val t = HapticThrottle()
        assertTrue(t.allow(HapticFeedbackType.SegmentFrequentTick, 0))
        assertFalse(t.allow(HapticFeedbackType.SegmentFrequentTick, 49))
        assertTrue(t.allow(HapticFeedbackType.TextHandleMove, 49))
        assertTrue(t.allow(HapticFeedbackType.SegmentFrequentTick, 50))
    }

    @Test
    fun sharedElementKeysMatchTheDesign() {
        assertEquals("media-42", sharedMediaKey(42))
    }
}
