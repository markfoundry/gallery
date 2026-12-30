package com.markfoundry.gallery.ui.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.Exif
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.LocationTable
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.PlaceIndex
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.GeoBounds
import com.markfoundry.gallery.domain.MapClusters
import com.markfoundry.gallery.domain.MapPoints
import com.markfoundry.gallery.domain.MapSummary
import com.markfoundry.gallery.domain.PrivateFolders
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What one build of the map was made from. Lists and tables compare by identity, never deeply. */
internal class MapSource(val items: List<MediaItem>, val hidden: Set<String>, val table: LocationTable, val canRead: Boolean) {
    fun same(o: MapSource) = o.items === items && o.table === table && o.canRead == canRead && o.hidden == hidden
}

/**
 * Everything the map screens draw from: the photos that have a place ([points], [clusters] by zoom), the counts of the
 * rest ([summary]) and the box around the places ([bounds], null when there are none). [canRead] is whether Photos may
 * read the places in photo files at all (ACCESS_MEDIA_LOCATION); without it the index stays empty by design.
 */
@Immutable
class MapData internal constructor(
    val points: MapPoints,
    val summary: MapSummary,
    val clusters: MapClusters,
    val bounds: GeoBounds?,
    val canRead: Boolean,
    /** The items the "no location" count is of (videos, and photos read with no place in them), for the page it opens. */
    internal val unlocated: List<MediaItem>,
    internal val source: MapSource,
)

internal object MapHub {
    /**
     * The map of [items] (hidden albums left out, as everywhere) at the places in [table]. Returns [previous] itself when
     * it was made from the same inputs, and keeps its clusters when the photos and their places did not change. Call on
     * a background thread.
     */
    fun build(items: List<MediaItem>, hidden: Set<String>, table: LocationTable, canRead: Boolean, previous: MapData?): MapData {
        val source = MapSource(items, hidden, table, canRead)
        val before = previous ?: last
        if (before != null && before.source.same(source)) return before
        val visible = Albums.visibleItems(items, hidden)
        val built = MapPoints.of(visible, locate = { table[it.id] }, known = { table.knows(it) })
        val clusters = before?.clusters?.withPoints(built.points) ?: MapClusters(built.points)
        return MapData(built.points, built.summary, clusters, built.points.bounds(), canRead, built.unlocated, source).also(::keep)
    }

    /**
     * The albums the map leaves out: the hidden ones, and the blurred folders while they are blurred. A dot, a place and a
     * date of a blurred folder's photo are a picture of it too (docs/PRIVATE-BLUR.md); "Show blurred folders" brings them back.
     */
    fun hiddenFor(hidden: Set<String>, folders: PrivateFolders): Set<String> = if (!folders.any || folders.revealed) hidden else hidden + folders.keys

    private val lock = Any()

    /** How many screens use the map's data right now (the Utilities card, the Map screen). */
    private var users = 0

    /** The newest build in this process: a screen that opens while another is open starts from it instead of from nothing. */
    @Volatile private var last: MapData? = null

    /** [last], for a screen's first frame. */
    fun peek(): MapData? = last

    /** A screen that draws from the map's data is on. */
    fun enter() = synchronized(lock) { users++ }

    /** A screen is gone. When none is left the newest build goes too: it holds the library's items and need not outlive the screens. */
    fun leave() = synchronized(lock) {
        users = maxOf(users - 1, 0)
        if (users == 0) last = null
    }

    /** Only while a screen is on: a build that finishes after the last one left must not bring the library back to life. */
    private fun keep(data: MapData) = synchronized(lock) {
        if (users > 0) last = data
    }

    /** Starts over (tests). */
    internal fun reset() = synchronized(lock) {
        users = 0
        last = null
    }
}

/**
 * The map's data for this screen: null until the library and the saved places are read, then the latest [MapData],
 * rebuilt off the main thread when the library, hidden albums or places change. [read] starts the place index on the
 * photos it has not read yet (the Map screen does; the Utilities card only shows what is known). Also notices the location
 * permission being granted or taken away while the app was in the background.
 */
@Composable
internal fun rememberMapData(vm: LibraryViewModel, read: Boolean): MapData? {
    val context = LocalContext.current
    // First: it must be counted before the build below can finish and ask whether anybody is there to keep it for.
    DisposableEffect(Unit) {
        MapHub.enter()
        onDispose { MapHub.leave() }
    }
    val items by vm.items.collectAsStateWithLifecycle()
    val albums by remember(context) { OrganizeStores.albumPrefs(context) }.flow.collectAsStateWithLifecycle()
    val index = remember(context) { PlaceIndex.get(context) }
    val table by index.table.collectAsStateWithLifecycle()
    val loaded by index.loaded.collectAsStateWithLifecycle()
    var canRead by remember { mutableStateOf(Exif.canReadLocation(context)) }
    LifecycleResumeEffect(Unit) {
        canRead = Exif.canReadLocation(context)
        onPauseOrDispose {}
    }
    // index3: the place index forgets photos that are gone, so it only syncs with a read checked against MediaStore.
    val confirmed by vm.confirmedItems.collectAsStateWithLifecycle()
    if (read) LaunchedEffect(confirmed, index, canRead) { confirmed?.let(index::sync) }
    // blurfix2: the blurred folders are left out like hidden albums, and the newest build in the process is only a first
    // frame when it was made without them.
    val hidden = MapHub.hiddenFor(albums.hidden, PrivateBlur.current)
    val data by produceState(MapHub.peek()?.takeIf { it.source.hidden == hidden }, items, hidden, table, loaded, canRead) {
        val library = items
        if (library == null || !loaded) return@produceState
        val previous = value
        value = withContext(Dispatchers.Default) { MapHub.build(library, hidden, table, canRead, previous) }
    }
    return data
}
