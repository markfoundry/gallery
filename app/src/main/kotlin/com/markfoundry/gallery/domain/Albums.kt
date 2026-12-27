package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * A device folder, or an album the user made ([virtual]: photos from anywhere, no folder on the phone, [path]
 * empty; see [VirtualAlbums]). [items] is newest first, like the library.
 */
data class Album(
    val key: String,
    val name: String,
    val path: String,
    val items: List<MediaItem>,
    /** The photo the user chose as cover, while the album still shows it. */
    val chosenCover: MediaItem? = null,
) {
    val count: Int get() = items.size

    val virtual: Boolean get() = VirtualAlbums.isKey(key)

    /** The chosen cover, else the newest item. Null only for an album of the user's own with nothing in it now. */
    val cover: MediaItem? get() = chosenCover ?: items.firstOrNull()

    /** Bytes on disk of everything in the folder. */
    val totalBytes: Long = items.sumOf { it.sizeBytes }
}

enum class CollectionKind(val title: String) {
    FAVORITES("Favorites"),
    VIDEOS("Videos"),
    SCREENSHOTS("Screenshots"),
    RECENT("Recently added"),
    TRASH("Trash"),
}

/** A smart collection's tile on the Albums tab. [cover] is null when it is empty, and always for Trash. */
data class CollectionSummary(val kind: CollectionKind, val count: Int, val cover: MediaItem?)

/** One card of the Library's Collections row (design 5.16), in row order. */
sealed interface RowCard {
    val key: String

    /** Memories (built by another area): the newest photo stands in as the cover. */
    data class Memories(val cover: MediaItem) : RowCard {
        override val key: String get() = "memories"
    }

    data class Collection(val summary: CollectionSummary) : RowCard {
        override val key: String get() = "c:${summary.kind.name}"
    }

    /** An album the user added to the row ("Show in Collections row"). */
    data class PinnedAlbum(val album: Album) : RowCard {
        override val key: String get() = "a:${album.key}"
    }
}

/** The chips under a collection's top bar (design 5.19). Single choice; ALL first. */
enum class CollectionChip(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    LONGER_THAN_A_MINUTE("Longer than 1 min"),
    THIS_MONTH("This month"),
    OLDER_THAN_A_YEAR("Older than a year"),
}

/** The Albums tab's folders after pins, hiding and sorting. */
data class ArrangedAlbums(val pinned: List<Album>, val others: List<Album>, val hidden: List<Album>) {
    val visible: List<Album> get() = pinned + others
}

object Albums {
    /** How long "Recently added" looks back. */
    const val RECENT_DAYS = 30

    /** The folder an item belongs to: its relative path, or the bucket name when the path is unknown. */
    fun keyOf(item: MediaItem): String = item.relativePath.ifEmpty { item.bucket }

    /** Folders (by relative path), the one with the newest photo first. Empty folders do not exist here. */
    fun from(items: List<MediaItem>): List<Album> =
        items.groupBy(::keyOf)
            .map { (path, list) ->
                Album(
                    key = path,
                    name = list.first().bucket.ifEmpty { path.trimEnd('/').substringAfterLast('/') }.ifEmpty { "Other" },
                    path = path,
                    items = list,
                )
            }
            .sortedByDescending { it.items.first().takenMs }

    fun isScreenshot(item: MediaItem): Boolean =
        item.relativePath.contains("screenshot", ignoreCase = true) || item.bucket.contains("screenshot", ignoreCase = true)

    /** Added to the library within [RECENT_DAYS]; falls back to the capture time when the added time is unknown. */
    fun isRecent(item: MediaItem, nowMs: Long): Boolean {
        val addedMs = if (item.addedSec > 0) item.addedSec * 1000 else item.takenMs
        return addedMs > nowMs - RECENT_DAYS * 86_400_000L
    }

    /** Items of a smart collection. TRASH is not here: the trash is loaded separately. */
    fun collection(kind: CollectionKind, items: List<MediaItem>, nowMs: Long = System.currentTimeMillis()): List<MediaItem> =
        when (kind) {
            CollectionKind.FAVORITES -> items.filter { it.favorite }
            CollectionKind.VIDEOS -> items.filter { it.isVideo }
            CollectionKind.SCREENSHOTS -> items.filter(::isScreenshot)
            CollectionKind.RECENT -> items.filter { isRecent(it, nowMs) }
            CollectionKind.TRASH -> emptyList()
        }

    /**
     * Count and cover of every collection in one pass over the library ([items] newest first, so the
     * first match is the cover). Recently added uses the most recently added item as its cover.
     */
    fun summaries(items: List<MediaItem>, trashed: List<MediaItem>, nowMs: Long = System.currentTimeMillis()): List<CollectionSummary> {
        var favorites = 0
        var videos = 0
        var screenshots = 0
        var recent = 0
        var favCover: MediaItem? = null
        var videoCover: MediaItem? = null
        var shotCover: MediaItem? = null
        var recentCover: MediaItem? = null
        for (item in items) {
            if (item.favorite) {
                favorites++
                if (favCover == null) favCover = item
            }
            if (item.isVideo) {
                videos++
                if (videoCover == null) videoCover = item
            }
            if (isScreenshot(item)) {
                screenshots++
                if (shotCover == null) shotCover = item
            }
            if (isRecent(item, nowMs)) {
                recent++
                if (recentCover == null || item.addedSec > recentCover.addedSec) recentCover = item
            }
        }
        return listOf(
            CollectionSummary(CollectionKind.FAVORITES, favorites, favCover),
            CollectionSummary(CollectionKind.VIDEOS, videos, videoCover),
            CollectionSummary(CollectionKind.SCREENSHOTS, screenshots, shotCover),
            CollectionSummary(CollectionKind.RECENT, recent, recentCover),
            CollectionSummary(CollectionKind.TRASH, trashed.size, null),
        )
    }

    /**
     * The library without the items of hidden albums (design 5.18: hidden albums leave the timeline and search). The
     * same list and hidden set give the same list back (by identity), so what is kept by list, like the search
     * index's library part, survives a recomposition.
     */
    fun visibleItems(items: List<MediaItem>, hidden: Set<String>): List<MediaItem> =
        if (hidden.isEmpty()) items else visible(items, hidden)

    private val visible = LastVisible()

    /** The last [visibleItems] result, for the very same list and an equal hidden set. */
    private class LastVisible {
        private var items: List<MediaItem>? = null
        private var hidden: Set<String> = emptySet()
        private var result: List<MediaItem> = emptyList()

        @Synchronized
        operator fun invoke(items: List<MediaItem>, hidden: Set<String>): List<MediaItem> {
            if (items === this.items && hidden == this.hidden) return result
            val r = items.filter { keyOf(it) !in hidden }
            this.items = items
            this.hidden = hidden
            result = r
            return r
        }
    }

    /**
     * The Collections row: Memories (when there is a photo to show), Favorites (always, even empty), then Videos,
     * Screenshots and Recently added when they have items, then the albums added to the row in the order they were
     * added. Trash is a tool card, not part of the row.
     */
    fun row(summaries: List<CollectionSummary>, rowAlbums: List<Album>, newest: MediaItem?): List<RowCard> = buildList {
        if (newest != null) add(RowCard.Memories(newest))
        for (s in summaries) {
            if (s.kind == CollectionKind.TRASH) continue
            if (s.kind == CollectionKind.FAVORITES || s.count > 0) add(RowCard.Collection(s))
        }
        rowAlbums.forEach { add(RowCard.PinnedAlbum(it)) }
    }

    /** The albums of [prefs]' Collections row that still exist and are not hidden, in the order they were added. */
    fun rowAlbums(albums: List<Album>, prefs: AlbumPrefs): List<Album> {
        val byKey = albums.associateBy { it.key }
        return prefs.inRow.mapNotNull { key -> byKey[key]?.takeIf { key !in prefs.hidden } }
    }

    /** Chips a collection offers. "Slow motion" is left out: nothing in the index marks it. */
    fun chips(kind: CollectionKind): List<CollectionChip> = when (kind) {
        CollectionKind.FAVORITES -> listOf(CollectionChip.ALL, CollectionChip.PHOTOS, CollectionChip.VIDEOS)
        CollectionKind.VIDEOS -> listOf(CollectionChip.ALL, CollectionChip.LONGER_THAN_A_MINUTE)
        CollectionKind.SCREENSHOTS -> listOf(CollectionChip.ALL, CollectionChip.THIS_MONTH, CollectionChip.OLDER_THAN_A_YEAR)
        CollectionKind.RECENT, CollectionKind.TRASH -> emptyList()
    }

    /** [items] narrowed by [chip]; dates are local to [zone]. Undated items are never "this month" or "older". */
    fun applyChip(chip: CollectionChip, items: List<MediaItem>, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): List<MediaItem> {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val yearAgo = today.minusYears(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return when (chip) {
            CollectionChip.ALL -> items
            CollectionChip.PHOTOS -> items.filter { !it.isVideo }
            CollectionChip.VIDEOS -> items.filter { it.isVideo }
            CollectionChip.LONGER_THAN_A_MINUTE -> items.filter { it.isVideo && it.durationMs > 60_000 }
            CollectionChip.THIS_MONTH -> items.filter { it.takenMs >= monthStart }
            CollectionChip.OLDER_THAN_A_YEAR -> items.filter { it.takenMs in 1 until yearAgo }
        }
    }

    /**
     * "9,412 items, DCIM/Camera": the album detail subtitle. The folder is left out when it is what the title already says
     * ("3 items" under "Download", not "3 items, Download").
     */
    fun detailLine(album: Album, locale: Locale = Locale.getDefault(), title: String = ""): String {
        val path = album.path.trimEnd('/').takeUnless { it == title }.orEmpty()
        return listOf(SizeFormat.items(album.count, locale), path).filter { it.isNotEmpty() }.joinToString(", ")
    }

    /** "Album, Camera, 9,412 items, pinned": what TalkBack reads for an album cover ("your album" for one the user made). */
    fun describe(name: String, count: Int, pinned: Boolean, locale: Locale = Locale.getDefault(), virtual: Boolean = false): String =
        listOfNotNull("Album", name, SizeFormat.items(count, locale), if (virtual) "your album" else null, if (pinned) "pinned" else null).joinToString(", ")

    /** Pinned folders first (in pin order), then the rest sorted by [AlbumPrefs.sort]; hidden ones aside. */
    fun arrange(albums: List<Album>, prefs: AlbumPrefs): ArrangedAlbums {
        val byKey = albums.associateBy { it.key }
        val hidden = albums.filter { it.key in prefs.hidden }.sortedWith(byName)
        val pinned = prefs.pinned.mapNotNull { key -> byKey[key]?.takeIf { key !in prefs.hidden } }
        val pinnedKeys = pinned.mapTo(HashSet()) { it.key }
        val rest = albums.filter { it.key !in pinnedKeys && it.key !in prefs.hidden }
        return ArrangedAlbums(pinned, sort(rest, prefs.sort), hidden)
    }

    fun sort(albums: List<Album>, sort: AlbumSort): List<Album> = when (sort) {
        // The newest photo, not the cover (a chosen cover can be old); an empty album of the user's own goes last.
        AlbumSort.RECENT -> albums.sortedWith(compareByDescending<Album> { it.items.firstOrNull()?.takenMs ?: Long.MIN_VALUE }.thenBy { it.key })
        AlbumSort.NAME -> albums.sortedWith(byName)
        AlbumSort.SIZE -> albums.sortedWith(compareByDescending<Album> { it.totalBytes }.thenByDescending { it.count }.thenBy { it.key })
    }

    private val byName: Comparator<Album> =
        compareBy<Album, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.key }

    /** First and last capture dates (epoch ms) of [items], ignoring unknown dates; null when none is known. */
    fun dateSpan(items: List<MediaItem>): Pair<Long, Long>? {
        var min = Long.MAX_VALUE
        var max = Long.MIN_VALUE
        for (item in items) {
            if (item.takenMs <= 0) continue
            if (item.takenMs < min) min = item.takenMs
            if (item.takenMs > max) max = item.takenMs
        }
        return if (min == Long.MAX_VALUE) null else min to max
    }

    /** "December 2025" when the span is inside one month, else "Jan 2024 – Dec 2025"; null without dates. */
    fun spanLabel(span: Pair<Long, Long>?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
        if (span == null) return null
        val a = Instant.ofEpochMilli(span.first).atZone(zone)
        val b = Instant.ofEpochMilli(span.second).atZone(zone)
        if (a.year == b.year && a.month == b.month) return a.format(DateTimeFormatter.ofPattern("MMMM yyyy", locale))
        val short = DateTimeFormatter.ofPattern("MMM yyyy", locale)
        return "${a.format(short)} – ${b.format(short)}"
    }
}

/** The status lines of the Library's tool cards (design 5.16). Null when the app cannot know it yet: no line then. */
object ToolStatus {
    fun trash(count: Int, locale: Locale = Locale.getDefault()): String = if (count == 0) "Empty" else SizeFormat.items(count, locale)

    /** Never the item count: a locked vault does not say what it holds. */
    fun vault(setUp: Boolean?): String? = when (setUp) {
        null -> null
        true -> "Locked"
        false -> "Not set up"
    }

    /** "Off" until People is turned on; the count and scan progress come from People itself. */
    fun people(enabled: Boolean?, given: String? = null): String? = when (enabled) {
        false -> "Off"
        else -> given
    }
}
