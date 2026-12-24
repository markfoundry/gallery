package com.markfoundry.gallery.ui.memories

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.CityTable
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.LocationTable
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.PlaceIndex
import com.markfoundry.gallery.data.PlaceNames
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.Memories
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.domain.MemoryBook
import com.markfoundry.gallery.domain.MemoryPrefs
import com.markfoundry.gallery.domain.Trip
import com.markfoundry.gallery.domain.Trips
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** What one build of the memories depends on. The library and the locations compare by identity: never deeply. */
internal class BookInput(
    val items: List<MediaItem>,
    val hiddenAlbums: Set<String>,
    val prefs: MemoryPrefs,
    val locations: LocationTable,
    val day: Long,
    val nowMs: Long,
    val zone: ZoneId,
    val locale: Locale,
) {
    fun sameTrips(o: BookInput?) = o != null && o.items === items && o.hiddenAlbums == hiddenAlbums &&
        o.locations === locations && o.zone == zone

    fun sameBook(o: BookInput?) = sameTrips(o) && o!!.prefs == prefs && o.day == day && o.locale == locale
}

/**
 * The memories every screen shows, built once off the main thread and shared by the Photos strip and the Memories
 * screens (they ask with the same inputs, so the second asks get the cached book). Also owns the small file of hidden
 * memories and chosen covers ([prefs]), and the shared-element targets.
 */
internal object MemoriesHub {
    @Volatile private var store: JsonFileState<MemoryPrefs>? = null
    @Volatile private var cities: CityTable? = null
    @Volatile private var citiesRead = false

    private var last: BookInput? = null
    private var visible: List<MediaItem> = emptyList()
    private var trips: List<Trip> = emptyList()

    /** The newest book, for a strip that is composed again after scrolling away (no empty frame). */
    @Volatile var latest: MemoryBook? = null
        private set

    /** For snackbars that must outlive the screen that started them. */
    val scope = MainScope()

    /** Hidden memories and chosen covers: `files/memories.json`, never AppSettings. */
    fun prefs(context: Context): JsonFileState<MemoryPrefs> = store ?: synchronized(this) {
        store ?: JsonFileState(File(context.applicationContext.filesDir, "memories.json"), MemoryPrefs::fromJson, MemoryPrefs::toJson)
            .also { store = it }
    }

    /** Builds (or reuses) the book. Call on a background thread. */
    @Synchronized
    fun book(context: Context, input: BookInput): MemoryBook {
        val previous = last
        latest?.let { if (input.sameBook(previous)) return it }
        if (!input.sameTrips(previous)) {
            visible = Albums.visibleItems(input.items, input.hiddenAlbums)
            val table = cities(context)
            trips = if (input.locations.size == 0) emptyList() else {
                Trips.detect(visible, { input.locations[it.id] }, input.zone).map { it.copy(name = PlaceNames.name(it, table)) }
            }
        }
        val book = Memories.build(visible, input.nowMs, input.zone, input.locale, trips, input.prefs)
        last = input
        latest = book
        return book
    }

    /** A memory that is not in the book (a day no longer recent); null when nothing is left of it. Background thread. */
    @Synchronized
    fun resolve(id: String): Memory? {
        val input = last ?: return null
        return Memories.resolve(id, visible, input.nowMs, input.zone, input.locale, trips, input.prefs)
    }

    private fun cities(context: Context): CityTable? {
        if (!citiesRead) {
            cities = CityTable.load(context)
            citiesRead = true
        }
        return cities
    }

    /** The strip card the user opened, so only it flies to the memory's hero and back (design 5.37 motion). */
    var stripTarget by mutableStateOf<String?>(null)

    /** The same for a card on the Memories screen. */
    var listTarget by mutableStateOf<String?>(null)

    /** The strip fades in only the first time it appears in a process, not each time it scrolls back into view. */
    @Volatile var stripShown = false

    private val notices = MutableStateFlow<MemoryNotice?>(null)
    val notice: StateFlow<MemoryNotice?> = notices.asStateFlow()

    /** A message the Photos strip shows (a memory hidden from a detail that closed at once). */
    fun post(notice: MemoryNotice) {
        notices.value = notice
    }

    fun consumed(notice: MemoryNotice) {
        notices.compareAndSet(notice, null)
    }
}

/** A snackbar with an optional Undo, from a screen that has closed. */
internal class MemoryNotice(val message: String, val undo: (() -> Unit)?)

/**
 * The shared memories for this screen: null until the first build is ready (the library and the saved locations are
 * read), then the latest book. Rebuilds when the library, hidden albums, hidden memories, locations, the day or the
 * time zone change; also starts reading the locations of new photos.
 */
@Composable
internal fun rememberMemoryBook(vm: LibraryViewModel): MemoryBook? {
    val context = LocalContext.current
    val items by vm.items.collectAsStateWithLifecycle()
    val albumStore = remember(context) { OrganizeStores.albumPrefs(context) }
    val albums by albumStore.flow.collectAsStateWithLifecycle()
    val prefStore = remember(context) { MemoriesHub.prefs(context) }
    val prefs by prefStore.flow.collectAsStateWithLifecycle()
    val index = remember(context) { PlaceIndex.get(context) }
    val table by index.table.collectAsStateWithLifecycle()
    val loaded by index.loaded.collectAsStateWithLifecycle()
    val now = rememberNow()
    val zone = remember(now) { ZoneId.systemDefault() }
    val day = remember(now, zone) { Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay() }
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    // index3: the place index forgets photos that are gone, so it syncs only with a read checked against MediaStore.
    val confirmed by vm.confirmedItems.collectAsStateWithLifecycle()
    LaunchedEffect(confirmed, index) { confirmed?.let(index::sync) }
    val library = items
    val book by produceState(MemoriesHub.latest, library, albums.hidden, prefs, table, loaded, day, zone, locale) {
        if (library == null || !loaded) return@produceState
        val input = BookInput(library, albums.hidden, prefs, table, day, now, zone, locale)
        value = withContext(Dispatchers.Default) { MemoriesHub.book(context, input) }
    }
    return book
}

/** The time now, refreshed when the screen resumes and at every local midnight, so "Today" rolls over. */
@Composable
private fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LifecycleResumeEffect(Unit) {
        now = System.currentTimeMillis()
        onPauseOrDispose {}
    }
    LaunchedEffect(now) {
        delay(msToNextMidnight(now, ZoneId.systemDefault()))
        now = System.currentTimeMillis()
    }
    return now
}

/** Milliseconds from [nowMs] to the next local midnight, plus a second so the new day has begun. */
internal fun msToNextMidnight(nowMs: Long, zone: ZoneId): Long {
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val next = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return (next - nowMs).coerceAtLeast(0) + 1_000
}
