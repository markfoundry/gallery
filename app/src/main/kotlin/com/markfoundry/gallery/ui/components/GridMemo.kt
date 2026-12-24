package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Grouping
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.GridDirection
import com.markfoundry.gallery.settings.SortKey

/**
 * Section rows that outlive the screen showing them (docs/PERFORMANCE.md). A destination that leaves the navigation
 * host (the viewer opened over Photos, another tab, Settings) loses everything it remembered, and back on screen it
 * would group the whole library again on the main thread, in the very frame the photo flies back to its tile. For
 * the same list (by identity: every load is a new list) the grid gets the same rows at once instead, and [warm] builds
 * a new list's rows ahead on a background thread. Only library-sized lists are kept, the last [SIZE] of them, and
 * never a grid's with its own tile source (the Vault).
 */
internal object GridRowsMemo {
    const val SIZE = 3

    /** Smaller lists group in well under a millisecond: not worth keeping. */
    const val MIN_ITEMS = 500

    private class Entry(
        val source: List<MediaItem>,
        val direction: GridDirection,
        val sortKey: SortKey,
        val grouped: Boolean,
        val rows: GridRows,
    )

    private val entries = ArrayList<Entry>(SIZE)

    /** The rows of [items] in [direction] (the caller's list, not reversed), sectioned by [sortKey] when [grouped]. */
    fun of(items: List<MediaItem>, direction: GridDirection, sortKey: SortKey, grouped: Boolean, keep: Boolean = true): GridRows {
        if (!keep || items.size < MIN_ITEMS) return build(items, direction, sortKey, grouped)
        find(items, direction, sortKey, grouped)?.let { return it }
        val built = build(items, direction, sortKey, grouped)
        synchronized(this) {
            // Built meanwhile on another thread: keep the first, so everyone shares one.
            find(items, direction, sortKey, grouped)?.let { return it }
            entries.add(0, Entry(items, direction, sortKey, grouped, built))
            while (entries.size > SIZE) entries.removeAt(entries.lastIndex)
        }
        return built
    }

    /** Builds [items]' rows for each of [granularities] now (call it off the main thread), so the grid finds them ready. */
    fun warm(items: List<MediaItem>, direction: GridDirection, sortKey: SortKey, granularities: List<Granularity>) {
        val rows = of(items, direction, sortKey, grouped = true)
        granularities.forEach { rows.rows(it) }
    }

    @Synchronized
    private fun find(items: List<MediaItem>, direction: GridDirection, sortKey: SortKey, grouped: Boolean): GridRows? {
        val i = entries.indexOfFirst { it.source === items && it.direction == direction && it.sortKey == sortKey && it.grouped == grouped }
        if (i < 0) return null
        val e = entries.removeAt(i)
        entries.add(0, e)
        return e.rows
    }

    @Synchronized
    internal fun clear() = entries.clear()

    private fun build(items: List<MediaItem>, direction: GridDirection, sortKey: SortKey, grouped: Boolean) =
        GridRows(GridOrder.displayed(items, direction), Grouping.dateOf(sortKey)?.takeIf { grouped })
}
