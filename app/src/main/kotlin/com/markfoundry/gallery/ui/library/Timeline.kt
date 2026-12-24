package com.markfoundry.gallery.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.traced
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.components.GridRowsMemo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the Photos list depends on besides the library itself. */
internal data class TimelineKey(val hideScreenshots: Boolean, val sortKey: SortKey, val descending: Boolean) {
    constructor(settings: AppSettings) : this(settings.hideScreenshots, settings.sortKey, settings.sortDescending)
}

/**
 * The Photos list: the library without screenshots when they are hidden, in the chosen order. The last one is kept by
 * the identity of the library list it came from (docs/PERFORMANCE.md), so Photos coming back on screen (from the
 * viewer, another tab, Settings) gets the same list, and with it the grid's rows from [GridRowsMemo], at once.
 */
internal object TimelineMemo {
    private var source: List<MediaItem>? = null
    private var key: TimelineKey? = null
    private var shown: List<MediaItem>? = null

    @Synchronized
    fun peek(library: List<MediaItem>, key: TimelineKey): List<MediaItem>? = shown?.takeIf { source === library && this.key == key }

    fun get(library: List<MediaItem>, key: TimelineKey): List<MediaItem> {
        peek(library, key)?.let { return it }
        val built = build(library, key)
        synchronized(this) {
            source = library
            this.key = key
            shown = built
        }
        return built
    }

    fun build(library: List<MediaItem>, key: TimelineKey): List<MediaItem> = traced("PhotosTab.shown") {
        val base = if (key.hideScreenshots) library.filterNot(Albums::isScreenshot) else library
        Sorting.apply(base, key.sortKey, key.descending)
    }
}

/**
 * The Photos list for [library] and [settings]. The first one (cold start) is built at once, as the grid needs it for
 * its first frame. After that a new load or a new order is sorted, and its rows grouped, on a background thread while
 * the grid keeps showing the previous list for those few frames; nothing of it runs in a frame.
 */
@Composable
internal fun rememberTimeline(library: List<MediaItem>, settings: AppSettings): List<MediaItem> {
    val key = TimelineKey(settings)
    val state = remember { mutableStateOf(TimelineMemo.get(library, key)) }
    val direction = settings.gridDirection
    val grouping = settings.grouping
    // The groupings a pinch can reach are warmed too, as the grid itself does (MediaGrid's prebuild).
    val warm = if (settings.autoGroupingOnZoom && settings.pinchToZoomColumns) Granularity.entries.filter { it >= grouping } else listOf(grouping)
    LaunchedEffect(library, key, direction, warm) {
        state.value = TimelineMemo.peek(library, key) ?: withContext(Dispatchers.Default) {
            TimelineMemo.get(library, key).also { GridRowsMemo.warm(it, direction, key.sortKey, warm) }
        }
    }
    return state.value
}
