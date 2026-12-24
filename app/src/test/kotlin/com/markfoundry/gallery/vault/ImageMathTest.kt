package com.markfoundry.gallery.vault

import org.junit.Assert.assertEquals
import org.junit.Test

class ImageMathTest {
    @Test
    fun sampleSizeKeepsTheShorterSideAtOrAboveTheTarget() {
        assertEquals(1, sampleSizeFor(400, 300, 512))
        assertEquals(2, sampleSizeFor(4000, 3000, 1024))
        assertEquals(8, sampleSizeFor(4000, 3000, 256))
        assertEquals(8, sampleSizeFor(3000, 4000, 256))
        assertEquals(1, sampleSizeFor(0, 0, 256))
    }
}
