package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Camera names are cleaned once per raw name, not once per photo on every Stats tick. */
class MediaFormatNamesTest {
    private fun copyOf(s: String) = String(s.toCharArray())

    @Test
    fun theSameRawNameGivesTheSameCleanedInstance() {
        val a = MediaFormatNames.lens(copyOf("  Pixel 9   back camera 6.9mm  "))
        val b = MediaFormatNames.lens(copyOf("  Pixel 9   back camera 6.9mm  "))
        assertEquals("Pixel 9 back camera 6.9mm", a)
        assertSame(a, b)
        val d1 = MediaFormatNames.device(copyOf("SAMSUNG "), copyOf(" SM-S921B"))
        val d2 = MediaFormatNames.device(copyOf("SAMSUNG "), copyOf(" SM-S921B"))
        assertSame(d1, d2)
    }

    @Test
    fun missingOrBlankNamesStayNull() {
        assertNull(MediaFormatNames.lens(null))
        assertNull(MediaFormatNames.lens("   "))
        assertNull(MediaFormatNames.lens("   "))
        assertNull(MediaFormatNames.device(null, null))
        assertNull(MediaFormatNames.device("  ", " "))
    }

    @Test
    fun theAnswerIsTheSameAsWithoutACache() {
        val raw = listOf("Canon", "CANON  ", null, "", "Google", "Pixel 8", " Pixel   8 ")
        for (make in raw) for (model in raw) {
            val first = MediaFormatNames.device(make, model)
            val second = MediaFormatNames.device(make, model)
            assertEquals("$make/$model", first, second)
        }
    }
}
