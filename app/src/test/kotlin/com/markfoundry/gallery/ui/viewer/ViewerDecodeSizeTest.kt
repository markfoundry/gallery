package com.markfoundry.gallery.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerDecodeSizeTest {
    @Test
    fun noRequestUntilThePageIsMeasured() {
        assertNull(ViewerDecodeSize.of(0, 0))
        assertNull(ViewerDecodeSize.of(1080, 0))
        assertNull(ViewerDecodeSize.of(0, 2400))
    }

    @Test
    fun aMeasuredPageAsksForItsOwnSize() {
        assertEquals(1080 to 2400, ViewerDecodeSize.of(1080, 2400))
        assertEquals(1 to 1, ViewerDecodeSize.of(1, 1))
    }
}
