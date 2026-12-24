package com.markfoundry.gallery.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Review P1 #9: whole-image decodes (HEIC, AVIF, GIF) have a pixel budget and fail with a reason, not a crash. */
class DecodeBudgetTest {
    @Test
    fun onlyFormatsWithoutABandDecoderAreDecodedWhole() {
        for (m in listOf("image/heic", "image/heif", "image/avif", "image/gif", "image/x-unknown")) assertTrue(m, DecodeBudget.decodedWhole(m))
        for (m in listOf("image/jpeg", "IMAGE/JPEG", "image/png", "image/webp")) assertFalse(m, DecodeBudget.decodedWhole(m))
    }

    @Test
    fun theBudgetFollowsThePhonesMemoryBetweenTheBounds() {
        val gb = 1L shl 30
        assertEquals(DecodeBudget.MIN_PIXELS, DecodeBudget.forTotalMemory(gb / 2))
        assertEquals(3 * gb / 64, DecodeBudget.forTotalMemory(3 * gb))
        assertEquals(DecodeBudget.MAX_PIXELS, DecodeBudget.forTotalMemory(12 * gb))
        assertEquals(DecodeBudget.DEFAULT_PIXELS, DecodeBudget.forTotalMemory(0))
        // A 50 MP HEIC (8160 x 6120) is editable on a 4 GB phone; a 200 MP one is not on any phone.
        assertTrue(DecodeBudget.allows(8160, 6120, DecodeBudget.forTotalMemory(4 * gb)))
        assertFalse(DecodeBudget.allows(16320, 12240, DecodeBudget.forTotalMemory(16 * gb)))
    }

    @Test
    fun aKnownSizeAboveTheBudgetIsRefusedBeforeDecodingAndUnknownSizesPass() {
        try {
            DecodeBudget.checkBefore("image/heic", 16320, 12240, DecodeBudget.MAX_PIXELS)
            fail("expected ImageTooLargeException")
        } catch (e: ImageTooLargeException) {
            assertEquals(16320, e.width)
        }
        // Banded formats have no limit; an unknown size (0) is left to the decoder's header check.
        DecodeBudget.checkBefore("image/jpeg", 16320, 12240, DecodeBudget.MIN_PIXELS)
        DecodeBudget.checkBefore("image/heic", 0, 0, DecodeBudget.MIN_PIXELS)
    }
}
