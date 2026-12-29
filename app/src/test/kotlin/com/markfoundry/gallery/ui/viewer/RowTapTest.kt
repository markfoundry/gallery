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
    fun aRowWithNothingToDoGetsNoTap() {
        assertNull(rowTap(null, "Show in folder", null))
    }

    @Test
    fun aRowWithOnlyAnActionTapsIt() {
        var opened = false
        val tap = rowTap({ opened = true }, "Show on map", null)!!
        tap.run()
        assertTrue(opened)
        assertEquals("Show on map", tap.label)
    }
}
