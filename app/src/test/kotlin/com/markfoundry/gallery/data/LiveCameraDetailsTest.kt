package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.CameraDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCameraDetailsTest {
    private fun detail(model: String, modified: Long = 1_000) = CameraDetail("Google", model, null, modified, 5_000)

    private var loads = 0
    private fun live(stored: Map<Long, CameraDetail> = emptyMap()) = LiveCameraDetails {
        loads++
        stored
    }

    @Test
    fun theStoreIsReadOnceNoMatterHowOftenTheCountAsks() {
        val live = live(mapOf(1L to detail("Pixel 8")))
        repeat(5) { live.rows(); live.key() }
        assertEquals(1, loads)
        assertEquals(setOf(1L), live.rows().keys)
    }

    @Test
    fun savedBatchesGrowTheCountWithoutTouchingTheStoreAgain() {
        val live = live(mapOf(1L to detail("Pixel 8")))
        val before = live.key()
        live.add(mapOf(2L to detail("Pixel 9"), 3L to detail("Pixel 9")))
        assertEquals(setOf(1L, 2L, 3L), live.rows().keys)
        assertTrue(live.key() != before)
        assertEquals(1, loads)
    }

    @Test
    fun aPhotoReadAgainReplacesItsRowAndMovesTheKey() {
        val live = live(mapOf(1L to detail("Pixel 8", modified = 1_000)))
        val before = live.key()
        live.add(mapOf(1L to detail("Pixel 8", modified = 2_000)))
        assertEquals(1, live.rows().size)
        assertTrue(live.key() != before)
    }

    @Test
    fun aBatchThatArrivedBeforeTheFirstReadIsNotOverwrittenByTheOlderStoredRow() {
        val live = live(mapOf(1L to detail("old", modified = 1_000)))
        live.add(mapOf(1L to detail("new", modified = 2_000)))
        assertEquals("new", live.rows().getValue(1L).model)
    }
}
