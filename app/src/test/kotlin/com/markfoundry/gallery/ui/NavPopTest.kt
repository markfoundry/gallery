package com.markfoundry.gallery.ui

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavPopTest {
    private val stack = mutableListOf("photos", "viewer")
    private var closed = 0

    private fun close(from: String?) =
        NavPop.once(from, stack.lastOrNull(), stack.size > 1, before = { closed++ }) { stack.removeAt(stack.lastIndex) }

    @Test
    fun aDoubleClosePopsOnceAndRunsWhatGoesWithItOnce() {
        assertTrue(close("viewer"))
        assertFalse(close("viewer"))
        assertEquals(listOf("photos"), stack)
        assertEquals(1, closed)
    }

    @Test
    fun aLateCloseFromACoveredScreenLeavesTheOneOnTop() {
        stack += "person"
        assertFalse(close("viewer"))
        assertEquals(listOf("photos", "viewer", "person"), stack)
        assertEquals(0, closed)
    }

    @Test
    fun theStartDestinationIsNeverPopped() {
        stack.removeAt(1)
        assertFalse(close("photos"))
        assertEquals(listOf("photos"), stack)
        assertEquals(0, closed)
    }

    @Test
    fun noEntryPopsNothing() {
        stack.clear()
        assertFalse(close(null))
    }

    @Test
    fun noScreenPopsTheTopEntryByItself() {
        // popBackStack(route, ...) names where to stop and cannot empty the stack; the bare call is the helper's alone.
        val bare = SourceScan.files().filter { Regex("""\bpopBackStack\(\s*\)|\bnavigateUp\(""").containsMatchIn(SourceScan.code(it.second)) }
        assertEquals(listOf("ui/NavPop.kt"), bare.map { it.first })
    }
}
