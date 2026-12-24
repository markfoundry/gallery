package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionStateTest {
    private val items = (1L..5L).map { testItem(it) }

    @Test
    fun toggleAddRemove() {
        val s = SelectionState()
        assertFalse(s.active)
        s.toggle(2)
        s.add(3)
        s.add(3)
        assertEquals(2, s.count)
        assertTrue(s.contains(2))
        s.toggle(2)
        s.remove(9)
        assertEquals(setOf(3L), s.ids)
        s.clear()
        assertFalse(s.active)
    }

    @Test
    fun selectAllAndSelectedKeepListOrder() {
        val s = SelectionState()
        s.selectAll(items)
        assertTrue(s.isAllSelected(items))
        s.remove(1)
        assertFalse(s.isAllSelected(items))
        assertEquals(listOf(2L, 3L, 4L, 5L), s.selected(items).map { it.id })
        assertFalse(SelectionState().isAllSelected(emptyList()))
    }

    @Test
    fun retainDropsItemsThatLeftTheList() {
        val s = SelectionState(setOf(1L, 4L, 99L))
        s.retain(items)
        assertEquals(setOf(1L, 4L), s.ids)
    }

    @Test
    fun setReplacesTheSelection() {
        val s = SelectionState(setOf(1L))
        s.set(setOf(2L, 3L))
        assertEquals(setOf(2L, 3L), s.ids)
    }
}
