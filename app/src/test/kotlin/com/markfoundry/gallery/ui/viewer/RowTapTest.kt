package com.markfoundry.gallery.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RowTapTest {
    @Test
    fun aRowWithOnlyCopyCopiesOnATap() {
        var copied = 0
        val tap = rowTap(null, "Show in folder", { copied++ })!!
        assertEquals("Copy", tap.label)
        tap.run()
        assertEquals(1, copied)
    }

    @Test
    fun aCopyOnlyRowHasNoLongPressSoTalkBackSaysCopyOnce() {
        val tap = rowTap(null, "Show in folder", { })!!
        assertNull(tap.long)
        assertNull(tap.longLabel)
    }

    @Test
    fun aRowsOwnActionWinsAndKeepsItsLabel() {
        var opened = 0
        var copied = 0
        val tap = rowTap({ opened++ }, "Show in folder", { copied++ })!!
        assertEquals("Show in folder", tap.label)
        tap.run()
        assertEquals(1, opened)
        assertEquals(0, copied)
    }

    @Test
    fun aRowWithItsOwnActionStillCopiesOnALongPress() {
        var copied = 0
        val tap = rowTap({ }, "Show on map", { copied++ })!!
        assertEquals("Copy", tap.longLabel)
        tap.long!!()
        assertEquals(1, copied)
    }

    @Test
    fun aRowWithNothingToDoGetsNoTap() {
        assertNull(rowTap(null, "Show in folder", null))
    }

    @Test
    fun aRowWithOnlyAnActionTapsItAndHasNoLongPress() {
        var opened = false
        val tap = rowTap({ opened = true }, "Show on map", null)!!
        tap.run()
        assertTrue(opened)
        assertEquals("Show on map", tap.label)
        assertNull(tap.long)
        assertNull(tap.longLabel)
    }
}
