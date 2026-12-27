package com.markfoundry.gallery.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BannerActionTest {
    @Test
    fun anActionThatWaitsIsDisabledAndAnyOtherIsNot() {
        var taps = 0
        val live = BannerAction("Back up again") { taps++ }
        assertTrue(live.enabled)
        live.onClick()
        assertEquals(1, taps)
        val waiting = BannerAction.disabled("Back up again")
        assertFalse("shown dimmed", waiting.enabled)
        assertEquals("Back up again", waiting.label)
        waiting.onClick()
        assertEquals("and a tap does nothing", 1, taps)
        assertTrue(BannerAction("Dismiss") {}.enabled)
        assertFalse(BannerAction.disabled("a").enabled)
    }
}
