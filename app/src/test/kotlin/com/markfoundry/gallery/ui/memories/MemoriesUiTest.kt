package com.markfoundry.gallery.ui.memories

import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class MemoriesUiTest {
    @Test
    fun parallaxIsTheCardCentreAgainstTheRowCentre() {
        // A 1000 px row; a 200 px card.
        assertEquals(0f, parallaxFraction(400, 200, 0, 1000), 1e-6f)
        assertEquals(-1f, parallaxFraction(-100, 200, 0, 1000), 1e-6f)
        assertEquals(1f, parallaxFraction(900, 200, 0, 1000), 1e-6f)
        assertEquals(-0.5f, parallaxFraction(150, 200, 0, 1000), 1e-6f)
        assertEquals("clamped off screen", 1f, parallaxFraction(5000, 200, 0, 1000), 1e-6f)
        assertEquals("no viewport yet", 0f, parallaxFraction(0, 200, 0, 0), 1e-6f)
    }

    @Test
    fun theDayRollsOverJustAfterLocalMidnight() {
        val kolkata = ZoneId.of("Asia/Kolkata")
        val late = LocalDateTime.of(2026, 12, 24, 23, 59).atZone(kolkata).toInstant().toEpochMilli()
        assertEquals(61_000L, msToNextMidnight(late, kolkata))
        // The night the clocks go forward in London is 23 hours long.
        val london = ZoneId.of("Europe/London")
        val start = LocalDateTime.of(2026, 3, 29, 0, 0).atZone(london).toInstant().toEpochMilli()
        assertEquals(23 * 3_600_000L + 1_000L, msToNextMidnight(start, london))
    }

    @Test
    fun sizesComeFromTheSpacingGridAndMatchTheDesign() {
        assertEquals(118.dp, MemorySizes.stripWidth)
        assertEquals(10.dp, MemorySizes.gap)
        assertEquals(8.dp, MemorySizes.parallax)
        assertEquals(0.75f, CardStyle.STRIP.aspect, 1e-6f)
    }

    @Test
    fun thumbnailsSnapToSharedSizes() {
        assertEquals(256, thumbSize(100))
        assertEquals(512, thumbSize(354))
        assertEquals(1280, thumbSize(1080))
        assertEquals(1280, thumbSize(5000))
    }
}
