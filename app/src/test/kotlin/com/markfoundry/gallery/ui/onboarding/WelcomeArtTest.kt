package com.markfoundry.gallery.ui.onboarding

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WelcomeArtTest {
    private val spec = WelcomeArtSpec

    @Test
    fun fourCardsTiltedAsDesigned() {
        assertEquals(listOf(-7f, 6f, -2f, 5f), spec.cards.map { it.rotation })
        for (c in spec.cards) {
            assertTrue(c.toString(), c.x >= 0f && c.y >= 0f && c.x + c.width <= spec.WIDTH && c.y + c.height <= spec.HEIGHT)
        }
    }

    @Test
    fun itIs330OnThe360PhoneAnd200AtLargeText() {
        assertEquals(330f, spec.heightDp(360f, 780f, 1f), 0.01f)
        assertEquals(200f, spec.heightDp(360f, 780f, 1.5f), 0.01f)
        assertEquals("never smaller than the 150% size for text", 200f, spec.heightDp(360f, 780f, 2f), 0.01f)
        val between = spec.heightDp(360f, 780f, 1.3f)
        assertTrue(between in 200f..330f)
    }

    @Test
    fun aShortWindowShrinksIt() {
        // A phone on its side: 780 x 360.
        assertTrue(spec.heightDp(780f, 360f, 1f) < 200f)
        // A narrow phone keeps the proportions.
        assertEquals(320f * spec.HEIGHT / spec.WIDTH, spec.heightDp(320f, 780f, 1f), 0.01f)
    }

    @Test
    fun theArtFitsItsBoxAndKeepsItsShape() {
        assertEquals(2f, spec.scale(720f, 660f), 0.001f)
        // A wide box: limited by height, centred by the caller.
        assertEquals(1f, spec.scale(1000f, 330f), 0.001f)
    }

    @Test
    fun cardsFlyStraightAwayFromTheMiddle() {
        for (c in spec.cards) {
            assertEquals(0f, spec.flyOffset(c, 0f).getDistance(), 0.001f)
            val gone = spec.flyOffset(c, 1f)
            assertEquals(spec.WIDTH, gone.getDistance(), 0.01f)
            val dx = c.x + c.width / 2 - spec.WIDTH / 2
            val dy = c.y + c.height / 2 - spec.HEIGHT / 2
            // Same direction as the card's place relative to the middle.
            assertEquals(c.toString(), 1f, (gone.x * dx + gone.y * dy) / (spec.WIDTH * hypot(dx, dy)), 0.001f)
        }
    }
}
