package com.markfoundry.gallery.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import com.markfoundry.gallery.data.MediaItem

/** Which photos are selected in a grid. Selecting starts with a long press; [active] while anything is selected. */
class SelectionState {
    private val ids = mutableStateListOf<Long>()

    val active: Boolean get() = ids.isNotEmpty()
    val count: Int get() = ids.size

    fun contains(id: Long) = id in ids

    fun toggle(id: Long) {
        if (!ids.remove(id)) ids.add(id)
    }

    fun add(id: Long) {
        if (id !in ids) ids.add(id)
    }

    fun selectAll(items: List<MediaItem>) {
        ids.clear()
        ids.addAll(items.map { it.id })
    }

    fun clear() = ids.clear()

    fun selected(items: List<MediaItem>): List<MediaItem> = items.filter { it.id in ids }
}

@Composable
fun rememberSelectionState(): SelectionState = remember { SelectionState() }
