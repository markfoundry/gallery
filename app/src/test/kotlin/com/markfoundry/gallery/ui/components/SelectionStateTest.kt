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
        assertEquals(setOf(3L), s.ids)
        s.clear()
        assertFalse(s.active)
    }

    @Test
    fun selectAllAndSelectedKeepListOrder() {
        val s = SelectionState()
        s.selectAll(items)
        assertTrue(s.isAllSelected(items))
        s.toggle(1)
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

    @Test
    fun rangeSelectAndToggle() {
        val s = SelectionState()
        assertFalse(s.isRangeSelected(items, 1..3))
        s.toggleRange(items, 1..3)
        assertEquals(setOf(2L, 3L, 4L), s.ids)
        assertTrue(s.isRangeSelected(items, 1..3))
        // A partly selected range selects the rest; a full one clears.
        s.toggleRange(items, 0..2)
        assertEquals(setOf(1L, 2L, 3L, 4L), s.ids)
        s.toggleRange(items, 0..2)
        assertEquals(setOf(4L), s.ids)
        // Out-of-bounds and empty ranges are safe.
        s.toggleRange(items, 3..99)
        assertTrue(s.isRangeSelected(items, 3..4))
        assertFalse(s.isRangeSelected(items, 7 until 7))
    }

    @Test
    fun theAnchorIsTheLastItemSelected() {
        val s = SelectionState()
        s.toggle(2)
        assertEquals(2L, s.anchor)
        s.add(4)
        assertEquals(4L, s.anchor)
        // Deselecting keeps the anchor; clearing drops it.
        s.toggle(4)
        assertEquals(4L, s.anchor)
        s.clear()
        assertEquals(null, s.anchor)
    }

    @Test
    fun rangeToHereAddsEverythingBetweenInEitherDirection() {
        val s = SelectionState(setOf(5L))
        s.selectRange(items, 3, 1)
        assertEquals(setOf(2L, 3L, 4L, 5L), s.ids)
        assertEquals(2L, s.anchor)
        val t = SelectionState()
        t.selectRange(items, -3, 99)
        assertTrue(t.isAllSelected(items))
        SelectionState().selectRange(emptyList(), 0, 3)
    }

    @Test
    fun aSectionCircleSelectsTheRestOrClearsAll() {
        val s = SelectionState(setOf(1L, 9L))
        s.toggleSection(setOf(1L, 2L))
        assertEquals(setOf(1L, 2L, 9L), s.ids)
        s.toggleSection(setOf(1L, 2L))
        assertEquals(setOf(9L), s.ids)
        s.toggleSection(emptySet())
        assertEquals(setOf(9L), s.ids)
    }
}
