package com.markfoundry.gallery.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class TextScaleTest {
    private fun scale(system: Float, percent: Int) = effectiveFontScale(system, percent)

    @Test
    fun theAppSizeMultipliesThePhonesUpToTwice() {
        assertEquals(1f, scale(1f, 100), 0.001f)
        assertEquals(1.5f, scale(1f, 150), 0.001f)
        assertEquals(1.95f, scale(1.3f, 150), 0.001f)
        // Review P2: 2.0 x 150% used to be 3.0; the app's own size stops at Android's largest, 2.0.
        assertEquals(2f, scale(1.5f, 150), 0.001f)
        assertEquals(2f, scale(2f, 150), 0.001f)
    }

    @Test
    fun theCapNeverShrinksWhatThePhoneAlreadyAsksFor() {
        // A phone set above 2.0 keeps its own scale; only the app's extra is dropped.
        assertEquals(2.2f, scale(2.2f, 130), 0.001f)
        assertEquals(2f, scale(2f, 100), 0.001f)
    }

    @Test
    fun smallerTextIsTheReadersChoice() {
        assertEquals(0.8f, scale(1f, 80), 0.001f)
        assertEquals(1.6f, scale(2f, 80), 0.001f)
        // Out-of-range settings are held to 80 to 150.
        assertEquals(0.8f, scale(1f, 10), 0.001f)
        assertEquals(1.5f, scale(1f, 400), 0.001f)
    }
}
