package com.markfoundry.gallery.ui.cloudlib

import com.markfoundry.gallery.backup.cloud.removal.DeleteItem
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.library.CloudLibrary
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRows
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryState
import com.markfoundry.sealedbucket.backup.cloud.library.MarksPending
import com.markfoundry.sealedbucket.backup.cloud.library.ObjectsCheck
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn

/** The chips under the top bar (design 1 A). */
enum class LibraryFilter(val label: String) {
    ALL(CloudLibraryText.CHIP_ALL),
    NOT_ON_PHONE(CloudLibraryText.CHIP_NOT_ON_PHONE),
    VIDEOS(CloudLibraryText.CHIP_VIDEOS),
    NOT_RESTORED(CloudLibraryText.CHIP_NOT_RESTORED),

    /** What the user removed from Photos (docs/CLOUD_GRID.md): listed here, to show them in Photos again. */
    HIDDEN(CloudLibraryText.CHIP_HIDDEN),
}

/** What the user removed from Photos ([ids], object ids), and how the library shows some of them there again. */
class HiddenFromPhotos(val ids: StateFlow<Set<String>>, val show: (List<String>) -> Unit)

/** The one button a banner or a message offers. */
enum class PageAction(val label: String) {
    TRY_AGAIN(CloudLibraryText.TRY_AGAIN),
    USE_MOBILE_DATA(CloudLibraryText.USE_MOBILE_DATA),
    OPEN_BACKUP(CloudLibraryText.OPEN_BACKUP),
    SHOW_ALL(CloudLibraryText.SHOW_ALL),
}

/** WORKING: the loader with its words; GRID: the tiles under the [LibraryPage.status] line (and a [LibraryPage.banner] when there is one); MESSAGE: a state with a title and no tiles. */
enum class PageKind { WORKING, GRID, MESSAGE }

/**
 * The one line over the tiles that says what is on screen: how much is in the cloud, that it is being read or checked ([live]: TalkBack hears it and
 * the bar under it moves), that it is offline, or that the cloud cannot be read now ([warn]). Its [action] is the one thing to do about it.
 */
data class PageStatus(val text: String, val live: Boolean = false, val warn: Boolean = false, val action: PageAction? = null)

data class PageBanner(val text: String, val tone: BannerTone, val action: PageAction? = null)

data class PageMessage(val title: String, val body: String?, val action: PageAction?, val error: Boolean = false)

/** What the screen shows for one [LibraryState]: which page, its words, and whether Select and the chips are on. Pure: [CloudLibraryPage.of]. */
data class LibraryPage(
    val kind: PageKind,
    /** The list to draw, or [LibraryRows.EMPTY]. */
    val rows: LibraryRows,
    val banner: PageBanner? = null,
    val message: PageMessage? = null,
    /** GRID only: the state line over the tiles. */
    val status: PageStatus? = null,
    /** While reading: how far the read is (0..1), or null when it has no count yet. */
    val progress: Float? = null,
    /** Select, select-all and Restore wait until the list of this visit is complete. */
    val selectEnabled: Boolean = false,
    val showChips: Boolean = false,
    /**
     * Why "Delete from cloud" is off, in a sentence for its label, or null when it may be asked ([CloudLibraryPage.deleteOff]): stricter than
     * [selectEnabled], which a saved list that could not be checked and a list read in part also have.
     */
    val deleteOff: String? = DeleteText.OFF_LIST,
)

object CloudLibraryPage {
    /**
     * [host] is the bucket's endpoint when the shell knows it ("Connections to <host> are off"). What is on screen is the state line's (how much,
     * reading, checking, offline, mobile data, a cloud that cannot be read now); what is wrong with the list is a banner, the most urgent one only:
     * a part of the list that cannot be read (said only while a file may be missing with it),
     * items that are not shown, a comparison that could not be finished, a check that could not be made, items the list does not name yet,
     * then items the bucket lost, then the key file note.
     */
    fun of(state: LibraryState, host: String? = null, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): LibraryPage = when (state) {
        LibraryState.Idle -> working(CloudLibraryText.WORKING_TITLE, null)
        is LibraryState.Reading -> reading(state)
        is LibraryState.Ready -> ready(state, zone, locale)
        is LibraryState.Offline -> offline(state, zone, locale)
        is LibraryState.NeedsMeteredOk -> metered(state, locale)
        is LibraryState.Refused -> refused(state, host, zone, locale)
    }

    /**
     * The tone the list's banner is drawn in: its own, unless the restore card over it is a warning already ([cardWarns]). One warning at a
     * time takes the warning colours and the filled button; the second one is a quiet card with a text button.
     */
    fun bannerTone(tone: BannerTone, cardWarns: Boolean): BannerTone = if (cardWarns && tone == BannerTone.WARNING) BannerTone.NEUTRAL else tone

    /** Whether the bucket is being asked in [state] (the tiles may be fetched), or cannot be now (offline, mobile data not allowed, refused). */
    fun asks(state: LibraryState): Boolean = state !is LibraryState.Offline && state !is LibraryState.NeedsMeteredOk && state !is LibraryState.Refused

    /**
     * Why nothing may be deleted from the cloud in [state], or null. Only from the list of this visit, complete and fresh: checked against the
     * cloud now ([LibraryState.Ready.fresh]), its files listed and compared to the end with none left out ([LibraryHealth.complete]). A saved
     * list that could not be checked, a list still being checked and a list read in part show items to choose, and none of them may be deleted.
     */
    fun deleteOff(state: LibraryState): String? =
        if (state is LibraryState.Ready && state.fresh && state.health.complete) null else DeleteText.OFF_LIST

    /** The label of the bin: the action, and while it is off the reason ([off]; the phone not looked at yet is the screen's own, [DeleteText.OFF_PHONE]). */
    fun deleteLabel(off: String?): String = if (off == null) DeleteText.ACTION else "${DeleteText.ACTION}. $off"

    /** Why the bin is off over [page] drawing [rows], or null: the list's own reason, else that the phone was not looked at yet. Bulk and viewer. */
    fun binOff(page: LibraryPage, rows: LibraryRows): String? = page.deleteOff ?: DeleteText.OFF_PHONE.takeIf { rows is MarksPending }

    /** Whether the bin may be tapped with something [chosen]. */
    fun binOn(page: LibraryPage, rows: LibraryRows, chosen: Boolean): Boolean = binOff(page, rows) == null && page.selectEnabled && chosen

    private fun working(title: String, progress: Float?) =
        LibraryPage(PageKind.WORKING, LibraryRows.EMPTY, message = PageMessage(title, null, null), progress = progress)

    private fun reading(s: LibraryState.Reading): LibraryPage {
        val rows = s.rows
        // How far it is shows as the bar, not as numbers in the words.
        val progress = if (s.total > 0) (s.done.toFloat() / s.total).coerceIn(0f, 1f) else null
        if (rows == null || rows.size == 0) return working(CloudLibraryText.WORKING_TITLE, progress)
        // The saved list shows at once; a first read shows what has arrived. Either way the list is not complete yet: Select and Restore wait.
        val text = if (s.savedAtMs > 0) CloudLibraryText.CHECKING_NEW else CloudLibraryText.WORKING_TITLE
        return LibraryPage(PageKind.GRID, rows, status = PageStatus(text, live = true), progress = progress, showChips = true)
    }

    private fun ready(s: LibraryState.Ready, zone: ZoneId, locale: Locale): LibraryPage {
        val h = s.health
        val banner = when {
            // The state line says it.
            h.objects == ObjectsCheck.CHECKING -> null
            // A damaged part is said only while a file may be missing with it: once every file of the bucket is shown, nothing is.
            h.damaged && !h.complete -> PageBanner(
                if (h.lost > 0) CloudLibraryText.partialAndLost(h.lost, locale) else CloudLibraryText.INCOMPLETE_LIST,
                BannerTone.WARNING,
                // Another try reads the part again when the comparison did not finish (a part lost under it is one such) or more can be read.
                action = if (h.objects == ObjectsCheck.PARTIAL || (h.hidden > 0 && h.moreToRead)) PageAction.TRY_AGAIN else null,
            )
            // A deletion that cannot be read deletes nothing: what it named is shown again, and that is said even when every file is shown.
            h.damagedDeletes > 0 -> PageBanner(CloudLibraryText.damagedDeletes(h.damagedDeletes, locale), BannerTone.WARNING)
            // Try again is offered only when it can show more: past what one visit keeps, the same ones would be read again.
            h.hidden > 0 && !h.moreToRead && h.objects == ObjectsCheck.CHECKED -> PageBanner(CloudLibraryText.notShownForNow(h.hidden, locale), BannerTone.WARNING)
            h.hidden > 0 -> PageBanner(CloudLibraryText.notShown(h.hidden, locale), BannerTone.WARNING, action = PageAction.TRY_AGAIN)
            h.objects == ObjectsCheck.PARTIAL -> PageBanner(CloudLibraryText.COULD_NOT_CHECK, BannerTone.WARNING, action = PageAction.TRY_AGAIN)
            !s.fresh -> PageBanner(CloudLibraryText.notFresh(s.savedAtMs, zone, locale), BannerTone.NEUTRAL, action = PageAction.TRY_AGAIN)
            h.unlisted > 0 -> PageBanner(CloudLibraryText.repairing(h.unlisted, locale), BannerTone.INFO)
            h.lost > 0 -> PageBanner(CloudLibraryText.lost(h.lost, locale), BannerTone.WARNING)
            h.keyObjectMissing -> PageBanner(CloudLibraryText.KEY_OBJECT_MISSING, BannerTone.INFO)
            else -> null
        }
        if (s.rows.size == 0) {
            // "Nothing in the bucket yet" is a claim about the bucket: made only when its own files were compared, none is left out and no part of the list is unread.
            if (h.objects == ObjectsCheck.CHECKED && h.hidden == 0 && !h.damaged) {
                return LibraryPage(PageKind.MESSAGE, LibraryRows.EMPTY, message = PageMessage(CloudLibraryText.EMPTY_TITLE, CloudLibraryText.EMPTY_BODY, PageAction.OPEN_BACKUP))
            }
            if (h.objects == ObjectsCheck.CHECKING) return working(CloudLibraryText.CHECKING_LIBRARY, null)
            // No row and no such claim: the same words the banner would say over a grid, with its Try again.
            val said = banner?.takeIf { it.tone == BannerTone.WARNING || it.action != null }
            // Try again is there when another visit can change what is shown: not after a finished comparison with nothing more to read.
            val forNow = h.objects == ObjectsCheck.CHECKED && (h.hidden == 0 || !h.moreToRead)
            return LibraryPage(
                PageKind.MESSAGE, LibraryRows.EMPTY,
                message = PageMessage(CloudLibraryText.NOT_READ_TITLE, said?.text ?: if (h.damaged) CloudLibraryText.INCOMPLETE_LIST else CloudLibraryText.COULD_NOT_CHECK, if (forNow) null else PageAction.TRY_AGAIN),
            )
        }
        // A total is claimed only for a list that holds everything (or one saved earlier, which says its own time).
        val count = s.rows.entryCount
        val bytes = s.rows.entryBytes
        val status = when {
            h.objects == ObjectsCheck.CHECKING -> PageStatus(CloudLibraryText.checkingSoFar(count, bytes, locale), live = true)
            h.objects == ObjectsCheck.PARTIAL || h.hidden > 0 -> PageStatus(CloudLibraryText.soFar(count, bytes, locale))
            else -> PageStatus(CloudLibraryText.inCloud(count, bytes, locale))
        }
        return LibraryPage(PageKind.GRID, s.rows, banner = banner, status = status, selectEnabled = true, showChips = true, deleteOff = deleteOff(s))
    }

    private fun offline(s: LibraryState.Offline, zone: ZoneId, locale: Locale): LibraryPage {
        val rows = s.rows
        if (rows == null || rows.size == 0) {
            return LibraryPage(PageKind.MESSAGE, LibraryRows.EMPTY, message = PageMessage(CloudLibraryText.OFFLINE_TITLE, CloudLibraryText.OFFLINE_NO_LIST, PageAction.TRY_AGAIN))
        }
        return LibraryPage(PageKind.GRID, rows, status = PageStatus(CloudLibraryText.offline(s.savedAtMs, zone, locale)), showChips = true)
    }

    private fun metered(s: LibraryState.NeedsMeteredOk, locale: Locale): LibraryPage {
        val rows = s.rows
        if (rows == null || rows.size == 0) {
            return LibraryPage(PageKind.MESSAGE, LibraryRows.EMPTY, message = PageMessage(CloudLibraryText.METERED_TITLE, CloudLibraryText.meteredBody(s.estimateBytes, locale), PageAction.USE_MOBILE_DATA))
        }
        return LibraryPage(PageKind.GRID, rows, status = PageStatus(CloudLibraryText.metered(s.estimateBytes, locale), action = PageAction.USE_MOBILE_DATA), showChips = true)
    }

    private fun refused(s: LibraryState.Refused, host: String?, zone: ZoneId, locale: Locale): LibraryPage {
        if (s.why == CloudWhy.NOT_ALLOWED) {
            return LibraryPage(PageKind.MESSAGE, LibraryRows.EMPTY, message = PageMessage(CloudLibraryText.connectionsOffTitle(host), CloudLibraryText.CONNECTIONS_OFF_BODY, PageAction.OPEN_BACKUP, error = true))
        }
        val rows = s.rows
        if (rows != null && rows.size > 0) {
            return LibraryPage(
                PageKind.GRID, rows,
                status = PageStatus(CloudLibraryText.refusedBanner(s.why, s.savedAtMs, zone, locale), warn = true, action = PageAction.TRY_AGAIN),
                showChips = true,
            )
        }
        // The v1 words; only an unreachable bucket is worth trying again at once, the rest are put right in Back up first.
        val action = if (s.why == CloudWhy.NO_CONNECTION) PageAction.TRY_AGAIN else PageAction.OPEN_BACKUP
        return LibraryPage(PageKind.MESSAGE, LibraryRows.EMPTY, message = PageMessage(CloudLibraryText.refusedTitle(s.why), CloudLibraryText.refusedBody(s.why), action, error = true))
    }
}

/**
 * The tiles the grid draws for [rows] under a filter: one [MediaItem] per row (no name: the grid has none to show), and the way back from a
 * tile's id to the row and to the object's id. A tile id is negative, so it never shares a key or a shared element with a library photo, and is
 * stable for the object id.
 */
class CloudTiles(val rows: LibraryRows, val items: List<MediaItem>, private val rowOfTile: Map<Long, Int>, val filter: LibraryFilter = LibraryFilter.ALL) {
    fun rowOf(tileId: Long): Int = rowOfTile[tileId] ?: -1

    /** "Not on this phone" while which items are on it is not known ([MarksPending]): it lists none, and says it was not checked, not "Nothing here". */
    val phoneNotKnown: Boolean get() = filter == LibraryFilter.NOT_ON_PHONE && rows is MarksPending

    /** No tile under the chip, once made: "Nothing here". [EMPTY] are the tiles not made yet, which say nothing. */
    val nothingHere: Boolean get() = items.isEmpty() && this !== EMPTY

    /** The object ids of the tiles in order (what the viewer pages over). */
    val ids: List<String> by lazy(LazyThreadSafetyMode.NONE) { items.map { rows.id(rowOfTile.getValue(it.id)) } }

    /**
     * The tile a tap at [index] of a grid drawn from these tiles means; null for an index that is none of theirs (a tap in the frame the list
     * became shorter must open nothing, not end the app).
     */
    fun tapped(index: Int): MediaItem? = items.getOrNull(index)

    /** The place of [objectId] among the tiles, or -1. */
    fun indexOfObject(objectId: String): Int {
        val tile = tileId(objectId)
        return items.indexOfFirst { it.id == tile }
    }

    /** The object id of a tile. */
    fun idOf(tileId: Long): String? = rowOf(tileId).takeIf { it >= 0 }?.let(rows::id)

    /** The object ids of [selected]. */
    fun idsOf(selected: Collection<Long>): List<String> = selected.mapNotNull(::idOf)

    /** The object ids of [selected] that can be restored: an item the bucket lost is not selectable, so it is left out here. */
    fun restorable(selected: Collection<Long>): List<String> = selected.mapNotNull { t ->
        val row = rowOf(t)
        if (row < 0 || rows.lost(row)) null else rows.id(row)
    }

    fun restorableBytes(selected: Collection<Long>): Long = selected.sumOf { t ->
        val row = rowOf(t)
        if (row < 0 || rows.lost(row)) 0L else rows.sizeBytes(row)
    }

    companion object {
        val EMPTY = CloudTiles(LibraryRows.EMPTY, emptyList(), emptyMap())

        /**
         * The stand-in a covered page of the viewer is drawn for (`BlurredViewerPage` reads only whether it is a video): no name, folder, date or
         * address of the file; never in a grid.
         */
        fun coverItem(objectId: String, isVideo: Boolean): MediaItem = MediaItem(
            id = tileId(objectId), isVideo = isVideo, mime = "", name = "", takenMs = 0, dateSource = DateSource.UNKNOWN, sizeBytes = 0,
            width = 0, height = 0, durationMs = 0, bucket = "", relativePath = "", favorite = false,
        )

        /** A negative id made from the first 63 bits of the object id's hex (the Vault's rule); an id that is not hex still gets a stable one. */
        fun tileId(objectId: String): Long {
            val bits = objectId.take(16).toULongOrNull(16)?.toLong() ?: objectId.hashCode().toLong()
            return bits or Long.MIN_VALUE
        }

        /** The chosen tiles [selected] that [rows] still has: a list read again keeps the choice. None when there is no list. */
        /** The rows of [ids] as the delete sheet is handed them: each id once, with the size, kind and "on this phone" mark its tile showed. An id the rows do not name is left out. */
        fun deleteItems(rows: LibraryRows, ids: List<String>): List<DeleteItem> = ids.distinct().mapNotNull { id ->
            rows.indexOf(id).takeIf { it >= 0 }?.let { DeleteItem(id, rows.sizeBytes(it), rows.isVideo(it), rows.onPhone(it), rows.takenMs(it), rows.isPrivate(it)) }
        }

        fun stillThere(selected: Set<Long>, rows: LibraryRows): Set<Long> {
            if (selected.isEmpty()) return selected
            val live = HashSet<Long>(rows.size * 2)
            for (i in 0 until rows.size) live += tileId(rows.id(i))
            return selected.filterTo(HashSet()) { it in live }
        }

        fun of(rows: LibraryRows, filter: LibraryFilter, notRestored: Set<String> = emptySet(), hidden: Set<String> = emptySet()): CloudTiles {
            val keep = ArrayList<Int>(rows.size)
            for (i in 0 until rows.size) {
                val shown = when (filter) {
                    LibraryFilter.ALL -> true
                    LibraryFilter.NOT_ON_PHONE -> CloudThumbs.phoneOf(rows, i) == false
                    LibraryFilter.VIDEOS -> rows.isVideo(i)
                    LibraryFilter.NOT_RESTORED -> rows.id(i) in notRestored
                    LibraryFilter.HIDDEN -> rows.id(i) in hidden
                }
                if (shown) keep += i
            }
            val map = HashMap<Long, Int>(keep.size * 2)
            val items = ArrayList<MediaItem>(keep.size)
            for (i in keep) {
                val tile = tileId(rows.id(i))
                map[tile] = i
                val taken = rows.takenMs(i)
                items += MediaItem(
                    id = tile, isVideo = rows.isVideo(i), mime = rows.mime(i), name = "", takenMs = taken,
                    dateSource = if (taken > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = rows.sizeBytes(i),
                    width = rows.width(i), height = rows.height(i), durationMs = 0, bucket = "", relativePath = "", favorite = false,
                )
            }
            return CloudTiles(rows, items, map, filter)
        }
    }
}

/** What a tile offers TalkBack besides opening it (nothing needs a long press). */
enum class TileAction { RESTORE, INFO }

object TileActions {
    /**
     * Restore while Restore is on (the list of this visit is complete, [selectEnabled], as the bar's) and the bucket has the item ([lost] false). Info
     * opens the sheet the viewer shows, except for a [isPrivate] item while "Blur also in the viewer" is on ([blurInViewer]): there the viewer covers
     * even the photo opened and a tap shows it, so the name and folder are not offered here without it (opening the tile goes to that cover).
     */
    fun of(lost: Boolean, isPrivate: Boolean, selectEnabled: Boolean, blurInViewer: Boolean): List<TileAction> = buildList {
        if (selectEnabled && !lost) add(TileAction.RESTORE)
        if (!(isPrivate && blurInViewer)) add(TileAction.INFO)
    }

    /**
     * Whether the Info sheet of [id] holds the secure window (no screenshot, a blank Recents card): the item was private when its Info was opened
     * ([wasPrivate]), or it is now in [rows] (a folder marked since). The list read again without it keeps the first answer.
     */
    fun infoSecure(wasPrivate: Boolean, rows: LibraryRows, id: String): Boolean = wasPrivate || rows.indexOf(id).let { it >= 0 && rows.isPrivate(it) }
}

/**
 * The tiles last drawn in this visit, what they were made of, and the chip on. The library screen is made again after a trip to the viewer: its
 * first frame shows these (when the list is the same one) instead of no tiles at all, which read as "Nothing here" until the new ones were made,
 * and it opens on the chip it was left on. Kept by the visit; written on the main thread.
 */
class LastTiles {
    @Volatile private var made: Pair<TilesOf, CloudTiles>? = null
    var filter: LibraryFilter = LibraryFilter.ALL

    /** Whether the bucket could be asked when the visit last looked, and how many times that has changed: the loader's turn ([KeptLoader]). */
    @Volatile private var asked: Boolean? = null
    @Volatile var epoch: Int = 0
        private set

    /**
     * The turn for a list that [asks] the bucket or cannot now: a new one only when that changed. A screen made again after the viewer goes on
     * from the turn it left, so its loader is the one it left too.
     */
    fun turn(asks: Boolean): Int {
        if (asked != asks) {
            asked = asks
            epoch++
        }
        return epoch
    }

    /** The tiles made for [of] earlier in this visit, or null. */
    fun of(of: TilesOf): CloudTiles? = made?.takeIf { it.first == of }?.second

    fun keep(of: TilesOf, tiles: CloudTiles) {
        made = of to tiles
    }
}

/**
 * What a set of tiles is made of: the list (the very same one, not an equal one), the chip, the items that failed to restore, and under the
 * "Hidden from Photos" chip what was removed from Photos (under another chip a change of those makes no new tiles).
 */
class TilesOf(val rows: LibraryRows, val filter: LibraryFilter, val failed: List<String>, hidden: Set<String> = emptySet()) {
    val hidden: Set<String> = if (filter == LibraryFilter.HIDDEN) hidden else emptySet()

    override fun equals(other: Any?): Boolean = other is TilesOf && other.rows === rows && other.filter == filter && other.failed == failed && other.hidden == hidden

    override fun hashCode(): Int = ((System.identityHashCode(rows) * 31 + filter.hashCode()) * 31 + failed.hashCode()) * 31 + hidden.hashCode()
}

/**
 * The screen's state holder: the page for the library's state, the tiles for the chip chosen, and the taps (Use mobile data this time, Try again).
 * [scope] is the screen's own, for what it shows; what it reads lives in a scope of its own between [start] and [stop] (the screen on and off), so
 * leaving the screen, or the app, cancels the read and closes the connection that is open: nothing is read in the background. Writes nothing and
 * logs no name or id.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudLibraryController(
    private val library: CloudLibrary,
    private val restore: RestoreQueue,
    private val scope: CoroutineScope,
    private val host: () -> String? = { null },
    private val readContext: CoroutineContext = Dispatchers.Main.immediate,
    // "Use mobile data this time" was tapped earlier in this visit (on the library before a trip to the viewer): the thumbnails keep its rule.
    allowedBefore: Boolean = false,
    private val last: LastTiles = LastTiles(),
    // The object ids removed from Photos: the "Hidden from Photos" chip lists them.
    private val hidden: StateFlow<Set<String>> = MutableStateFlow(emptySet()),
) {
    private var reads: CoroutineScope? = null

    /** This screen's own tap: a read asks with it (the visit's tap holds in the library itself, so the list is not read again for it). */
    private var tapped = false
    private val allow = MutableStateFlow(allowedBefore)
    private val chosen = MutableStateFlow(last.filter)

    /** Mobile data was allowed for this visit (the tap lasts until the library is left): the thumbnails' rule, and their two lanes. */
    val allowMetered: StateFlow<Boolean> get() = allow
    val filter: StateFlow<LibraryFilter> get() = chosen

    val page: StateFlow<LibraryPage> = library.state
        .map { CloudLibraryPage.of(it, host()) }
        .stateIn(scope, SharingStarted.Eagerly, CloudLibraryPage.of(library.state.value, host()))

    /**
     * The tiles of the page under the chip chosen, made off the main thread and only for the newest list (a read that goes on sends many). Made again
     * only when the list, the chip or the failed items change: a restore's progress (every file) or a read's count must not make a new grid source,
     * which would start every tile's picture again. The first ones are those this visit drew last ([LastTiles]) when made of the same.
     */
    val tiles: StateFlow<CloudTiles> = combine(page, chosen, restore.state, hidden) { p, f, r, h -> TilesOf(p.rows, f, r.failedIds, h) }
        .distinctUntilChanged()
        .mapLatest { of -> of to (last.of(of) ?: CloudTiles.of(of.rows, of.filter, of.failed.toSet(), of.hidden)) }
        .flowOn(Dispatchers.Default)
        .onEach { (of, made) -> last.keep(of, made) }
        .map { it.second }
        .stateIn(scope, SharingStarted.Eagerly, last.of(TilesOf(page.value.rows, chosen.value, restore.state.value.failedIds, hidden.value)) ?: CloudTiles.EMPTY)

    /**
     * Changes each time the list goes between "the bucket cannot be asked now" (offline, mobile data not allowed, refused) and a state that asks it: a tile
     * drawn as a placeholder for "not now" must not stay in the loader's cache when the bucket can be reached again, so the loader is made again.
     */
    val epoch: StateFlow<Int> = library.state.map { CloudLibraryPage.asks(it) }.distinctUntilChanged().map(last::turn)
        .stateIn(scope, SharingStarted.Eagerly, last.epoch)

    /**
     * The chips offered: "Not restored" only while some item failed to restore, "Hidden from Photos" only while something was removed from
     * Photos (or while it is the chip on).
     */
    val chips: StateFlow<List<LibraryFilter>> = combine(restore.state, chosen, hidden) { r, f, h ->
        LibraryFilter.entries.filter {
            when (it) {
                LibraryFilter.NOT_RESTORED -> r.failedIds.isNotEmpty() || f == it
                LibraryFilter.HIDDEN -> h.isNotEmpty() || f == it
                else -> true
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, listOf(LibraryFilter.ALL, LibraryFilter.NOT_ON_PHONE, LibraryFilter.VIDEOS))

    /** The screen came on: read the list (the saved one shows at once). */
    fun start() {
        stop()
        reads = CoroutineScope(SupervisorJob() + readContext)
        read()
    }

    /** The screen went off (or the app): the read is cancelled and the connection closed. */
    fun stop() {
        reads?.cancel()
        reads = null
    }

    private fun read() {
        val scope = reads ?: return
        library.read(scope, tapped)
    }

    fun tryAgain() = read()

    fun useMobileData() {
        tapped = true
        allow.value = true
        read()
    }

    fun choose(filter: LibraryFilter) {
        chosen.value = filter
        last.filter = filter
    }

    /** What a banner's or a message's button does; Open Back up is the shell's. */
    fun act(action: PageAction, openBackup: () -> Unit) {
        when (action) {
            PageAction.TRY_AGAIN -> tryAgain()
            PageAction.USE_MOBILE_DATA -> useMobileData()
            PageAction.OPEN_BACKUP -> openBackup()
            PageAction.SHOW_ALL -> choose(LibraryFilter.ALL)
        }
    }
}
