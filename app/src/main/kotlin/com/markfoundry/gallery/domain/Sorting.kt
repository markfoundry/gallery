package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.SortKey

object Sorting {
    /** Ties are broken by id so the order is the same on every reload. */
    fun apply(items: List<MediaItem>, key: SortKey, descending: Boolean): List<MediaItem> {
        val base: Comparator<MediaItem> = when (key) {
            SortKey.TAKEN -> compareBy<MediaItem> { it.takenMs }
            SortKey.ADDED -> compareBy { it.addedSec }
            SortKey.MODIFIED -> compareBy { it.modifiedSec }
            SortKey.NAME -> compareBy { it.name.lowercase() }
            SortKey.SIZE -> compareBy { it.sizeBytes }
        }.thenBy { it.id }
        return items.sortedWith(if (descending) base.reversed() else base)
    }
}
