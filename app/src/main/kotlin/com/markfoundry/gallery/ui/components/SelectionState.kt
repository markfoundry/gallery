package com.markfoundry.gallery.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.markfoundry.gallery.data.MediaItem

/**
 * Which photos are selected in a grid. Selecting starts with a long press; [active] while anything is selected.
 *
 * Backed by one immutable set in a snapshot state, so a check is O(1) and every change is a single
 * state write (drag-select replaces the whole set at once). Read it in `derivedStateOf` from tiles
 * so a change only recomposes the tiles whose state flipped. Survives rotation via [rememberSelectionState].
 */
@Stable
class SelectionState(initial: Set<Long> = emptySet()) {
    var ids: Set<Long> by mutableStateOf(initial)
        private set

    val active: Boolean get() = ids.isNotEmpty()
    val count: Int get() = ids.size

    /** The item last toggled on; "Select range to here" runs from it. */
    var anchor: Long? = null
        private set

    fun contains(id: Long) = id in ids

    fun toggle(id: Long) {
        if (id in ids) {
            ids = ids - id
        } else {
            ids = ids + id
            anchor = id
        }
    }

    fun add(id: Long) {
        if (id !in ids) ids = ids + id
        anchor = id
    }

    /** Replaces the whole selection (drag-select, section select). */
    fun set(newIds: Set<Long>) {
        if (newIds != ids) ids = newIds
    }

    fun selectAll(items: List<MediaItem>) {
        ids = items.mapTo(HashSet(items.size)) { it.id }
    }

    /** True when every item at [range] in [items] is selected (a date section, say). */
    fun isRangeSelected(items: List<MediaItem>, range: IntRange): Boolean {
        val r = range.first.coerceAtLeast(0)..range.last.coerceAtMost(items.lastIndex)
        if (r.isEmpty()) return false
        val s = ids
        if (s.size < r.last - r.first + 1) return false
        for (i in r) if (items[i].id !in s) return false
        return true
    }

    /** Selects the whole [range], or clears it when it is already fully selected. */
    fun toggleRange(items: List<MediaItem>, range: IntRange) {
        val r = range.first.coerceAtLeast(0)..range.last.coerceAtMost(items.lastIndex)
        if (r.isEmpty()) return
        toggleSection(r.mapTo(HashSet(r.last - r.first + 1)) { items[it].id })
    }

    /** A section's select-all circle: selects every id in [section], or clears them all when all are selected. */
    fun toggleSection(section: Set<Long>) {
        if (section.isEmpty()) return
        ids = if (ids.containsAll(section)) ids - section else ids + section
    }

    /** Adds every item between indices [from] and [to] of [items] (either order), as "Select range to here" does. */
    fun selectRange(items: List<MediaItem>, from: Int, to: Int) {
        if (items.isEmpty()) return
        val lo = minOf(from, to).coerceIn(0, items.lastIndex)
        val hi = maxOf(from, to).coerceIn(0, items.lastIndex)
        val out = HashSet<Long>(ids.size + hi - lo + 1)
        out.addAll(ids)
        for (i in lo..hi) out.add(items[i].id)
        set(out)
        anchor = items[to.coerceIn(0, items.lastIndex)].id
    }

    fun isAllSelected(items: List<MediaItem>): Boolean = items.isNotEmpty() && ids.size >= items.size && items.all { it.id in ids }

    fun clear() {
        if (ids.isNotEmpty()) ids = emptySet()
        anchor = null
    }

    /** Drops ids that are no longer in [items] (trashed or deleted elsewhere). */
    fun retain(items: List<MediaItem>) {
        if (ids.isEmpty()) return
        val live = items.mapTo(HashSet(items.size)) { it.id }
        if (!live.containsAll(ids)) ids = ids.filterTo(HashSet()) { it in live }
    }

    /** The selected items in [items] order. */
    fun selected(items: List<MediaItem>): List<MediaItem> {
        val s = ids
        if (s.isEmpty()) return emptyList()
        return items.filter { it.id in s }
    }

    companion object {
        /** Above this the selection is not saved: the saved-state bundle has a hard size limit. */
        private const val MAX_SAVED = 10_000

        val Saver: Saver<SelectionState, LongArray> = Saver(
            save = { if (it.ids.size <= MAX_SAVED) it.ids.toLongArray() else LongArray(0) },
            restore = { SelectionState(it.toHashSet()) },
        )
    }
}

@Composable
fun rememberSelectionState(): SelectionState = rememberSaveable(saver = SelectionState.Saver) { SelectionState() }
