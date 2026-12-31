package com.markfoundry.gallery.cloudgrid

import com.markfoundry.gallery.data.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform

/**
 * What the Photos grid draws: the library as the phone has it ([local]), the list the timeline is made of ([shown]: the library, the moved tiles or
 * both, by [filter]) and the moved tiles in it ([tiles]). One value, so the grid never pairs a list with the tiles of another.
 */
class GridTimeline(
    val local: List<MediaItem>?,
    val shown: List<MediaItem>?,
    val tiles: MovedTiles,
    val filter: GridFilter,
    /** The moved records were read for this value. False (not yet, or the read failed): [tiles] being empty does not say a photo is no tile any more. */
    val read: Boolean = true,
    /** Moved photos that cannot be shown now (the bucket cannot be read on this phone): the grid says so in one line. */
    val unshown: Int = 0,
) {
    /** The grid differs from the plain library: there are moved tiles, or a filter is on. False: the screen draws exactly what it always drew. */
    val active: Boolean get() = tiles.items.isNotEmpty() || filter != GridFilter.ALL

    /** The chips are offered only while something was moved (or a filter is still on, so it can be taken off). */
    val showFilter: Boolean get() = active
}

/**
 * Makes the [GridTimeline] (docs/MOVE_TO_CLOUD.md 2.1): the library, the moved records and the removed set merged in one pass on [work], never on
 * the main thread, and published as one value. The records are read again ([records], blocking, on [io]) when [recordsChanged] ticks, **at most
 * once every [DEBOUNCE_MS]** (a move writes a record a file), when [placeChanged] does (another bucket) and at each [look] (Photos came on:
 * a photo's days in Trash may have run out, the recovery code may be another). **A read that says what the last one said publishes nothing**
 * (a check that writes a record a photo changes no tile), so the grid is not sorted and laid out again for it. No request is made and no list
 * of the bucket is read: a moved photo is in the grid because this phone's own record says so.
 *
 * Nothing thrown here reaches the screen: a read that fails ([records]: the journal, the destination's key) is no moved photo, marked as
 * not read ([GridTimeline.read]), until the next read (each start of Photos asks for one), and [warn] gets the class of what was thrown,
 * never a name.
 */
class GridTimelineSource(
    scope: CoroutineScope,
    local: StateFlow<List<MediaItem>?>,
    recordsChanged: Flow<*>,
    placeChanged: Flow<*>,
    hidden: Flow<Set<String>>,
    private val records: () -> MovedRead,
    work: CoroutineDispatcher = Dispatchers.Default,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val warn: (String) -> Unit = {},
    /** Once, when the first list with moved tiles is made: how many (the speed runs time the grid from the process's start to here). */
    private val onFirstTiles: (Int) -> Unit = {},
    /** What this phone's Trash holds now: a tile is drawn from its own Trash file only while that file is there with its size and date. */
    trash: Flow<List<MediaItem>> = kotlinx.coroutines.flow.flowOf(emptyList()),
    /** Which files are backed up: asked only while the filter is "Not backed up", so a backup that runs lays the grid out again only then. */
    marks: Flow<BackupMarks> = kotlinx.coroutines.flow.flowOf(BackupMarks.NONE),
) {
    val filter = MutableStateFlow(GridFilter.ALL)
    private val looks = MutableStateFlow(0)
    private var told = false

    /** Photos came on: the records are read again. */
    fun look() {
        looks.value++
    }

    private val moved: Flow<MovedRead> = combine(
        recordsChanged.conflate().transform {
            emit(Unit)
            delay(DEBOUNCE_MS)
        },
        placeChanged,
        looks,
    ) { _, _, _ -> }.conflate().map { read() }.flowOn(io).onStart { emit(MovedRead.UNREAD) }.distinctUntilChanged()

    private fun read(): MovedRead = try {
        records()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        warn("read: the moved photos could not be read, ${e.javaClass.simpleName}")
        MovedRead.UNREAD
    }

    private class Parts(val local: List<MediaItem>?, val moved: MovedRead, val hidden: Set<String>, val filter: GridFilter, val trash: List<MediaItem>)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val marksForFilter: Flow<BackupMarks> =
        filter.map { it == GridFilter.NOT_BACKED_UP }.distinctUntilChanged().flatMapLatest { if (it) marks else kotlinx.coroutines.flow.flowOf(BackupMarks.NONE) }

    val timeline: StateFlow<GridTimeline> = combine(
        combine(local, moved, hidden.distinctUntilChanged(), filter, trash, ::Parts),
        marksForFilter,
    ) { parts, marks ->
        val l = parts.local
        val m = parts.moved
        val h = parts.hidden
        val f = parts.filter
        val t = parts.trash
        // With no library yet, no tile says nothing either.
        var read = m.read && l != null
        val tiles = if (l == null) {
            MovedTiles.EMPTY
        } else {
            try {
                MovedTiles.of(m.items, l, h, m.copies, t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                warn("timeline: the moved tiles could not be made, ${e.javaClass.simpleName}")
                read = false
                MovedTiles.EMPTY
            }
        }
        CloudTileIndex.tiles = tiles
        if (!told && tiles.items.isNotEmpty()) {
            told = true
            onFirstTiles(tiles.items.size)
        }
        GridTimeline(l, l?.let { MovedTiles.merged(it, tiles, f, marks) }, tiles, f, read, m.unshown)
    }.conflate().flowOn(work).stateIn(scope, SharingStarted.Eagerly, GridTimeline(local.value, local.value, MovedTiles.EMPTY, GridFilter.ALL, read = false))

    companion object {
        const val DEBOUNCE_MS = 500L
    }
}
