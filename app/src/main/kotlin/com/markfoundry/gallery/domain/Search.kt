package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.Instant
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.lang.ref.SoftReference
import java.util.Locale

/** One understood piece of a search. Every term must match (AND); dates of the same kind are alternatives. */
sealed interface Term {
    val label: String

    /** Free text: matches the file name or the folder. */
    data class Word(val text: String) : Term {
        override val label: String get() = "“$text”"
    }

    data class Kind(val kind: MediaKind) : Term {
        override val label: String get() = kind.label
    }

    data class Year(val year: Int) : Term {
        override val label: String get() = year.toString()
    }

    /** 1 to 12, in any year unless a [Year] is also given. */
    data class InMonth(val month: Int) : Term {
        override val label: String get() = Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    }

    /** Day of the month; only produced next to a month name ("25 dec"). */
    data class Day(val day: Int) : Term {
        override val label: String get() = "Day $day"
    }

    data class Range(val preset: DatePreset) : Term {
        override val label: String get() = preset.label
    }

    /** One device folder, or one album the user made, by album key. */
    data class Folder(val key: String, val name: String) : Term {
        override val label: String get() = name
    }

    /** A chosen date (chip, suggestion or the filter sheet). */
    data class Date(val filter: DateFilter) : Term {
        override val label: String get() = filter.label
    }

    /** Strictly larger than [bytes]. */
    data class MinSize(val bytes: Long) : Term {
        override val label: String get() = "Over ${SizeFormat.bytes(bytes, Locale.ENGLISH)}"
    }

    // Tags (12-25): the user's own tags and ratings, found through the index's tag overlay ([SearchIndex.build]).

    /** The tag with this name (any case), typed as `#beach` or chosen as a chip. A tag that does not exist finds nothing. */
    data class Tag(val name: String) : Term {
        override val label: String get() = "#$name"
    }

    /** At least [stars] stars. */
    data class MinRating(val stars: Int) : Term {
        override val label: String get() = "Rated $stars+"
    }

    /** Any tag at all. */
    data object AnyTag : Term {
        override val label: String get() = "Has tag"
    }
}

/** Turns typed text into [Term]s. Pure: no Android types. */
object QueryParser {
    const val MIN_YEAR = 1900
    const val MAX_YEAR = 2100

    private val keywords: Map<String, MediaKind> = buildMap {
        for (w in listOf("photo", "photos", "picture", "pictures", "pic", "pics", "image", "images")) put(w, MediaKind.PHOTO)
        for (w in listOf("video", "videos", "movie", "movies")) put(w, MediaKind.VIDEO)
        for (w in listOf("screenshot", "screenshots")) put(w, MediaKind.SCREENSHOT)
        for (w in listOf("favorite", "favorites", "favourite", "favourites", "fav", "favs", "starred", "liked")) put(w, MediaKind.FAVORITE)
        for (w in listOf("large", "big", "huge")) put(w, MediaKind.LARGE)
    }

    /** Small words people type in a sentence ("videos from december"). Ignored unless they are all there is. */
    private val stopWords = setOf("from", "in", "of", "on", "at", "the", "and", "my", "with", "taken", "during", "a")

    private val englishMonths: Map<String, Int> = buildMap {
        for (m in Month.entries) {
            val full = m.getDisplayName(TextStyle.FULL, Locale.ENGLISH).lowercase(Locale.ROOT)
            put(full, m.value)
            put(full.take(3), m.value)
        }
        put("sept", 9)
    }

    // `#"road trip"` is a tag with a space in it; a quoted phrase is words; anything else runs to a space or comma.
    private val token = Regex("#\"([^\"]*)\"?|\"([^\"]*)\"?|[^\\s,;]+")
    private val ordinal = Regex("^(\\d{1,2})(st|nd|rd|th)?$")

    private data class Token(val text: String, val quoted: Boolean, val tag: Boolean = false)

    fun parse(text: String, locale: Locale = Locale.getDefault()): List<Term> {
        val tokens = token.findAll(text.lowercase(Locale.ROOT)).map { m ->
            val tagQuoted = m.groups[1]
            val quoted = m.groups[2]
            when {
                tagQuoted != null -> Token(tagQuoted.value.trim(), quoted = false, tag = true)
                quoted != null -> Token(quoted.value.trim(), true)
                else -> Token(m.value.trim('.', '!', '?', '(', ')'), false)
            }
        }.filter { it.text.isNotEmpty() }.toList()

        val out = ArrayList<Term>()
        val dropped = ArrayList<Term>()
        var i = 0
        while (i < tokens.size) {
            val t = tokens[i]
            if (t.quoted) {
                out += Term.Word(t.text)
                i++
                continue
            }
            val w = t.text
            // Tags: `#beach` or `#"road trip"`. A lone "#" or "##" is only text.
            if (t.tag || (w.length > 1 && w.startsWith("#"))) {
                val name = TagNames.clean(w)
                if (name.isNotEmpty()) {
                    out += Term.Tag(name)
                    i++
                    continue
                }
            }
            val next = tokens.getOrNull(i + 1)?.takeUnless { it.quoted }?.text

            val relative = relative(w, next)
            if (relative != null) {
                out += Term.Range(relative)
                i += 2
                continue
            }
            when (w) {
                "today" -> { out += Term.Range(DatePreset.TODAY); i++; continue }
                "yesterday" -> { out += Term.Range(DatePreset.YESTERDAY); i++; continue }
            }
            keywords[w]?.let {
                out += Term.Kind(it)
                i++
                continue
            }
            val month = month(w, locale)
            if (month != null) {
                out += Term.InMonth(month)
                val day = next?.let(::day)
                if (day != null) {
                    out += Term.Day(day)
                    i += 2
                } else {
                    i++
                }
                continue
            }
            year(w)?.let {
                out += Term.Year(it)
                i++
                continue
            }
            val day = day(w)
            val nextMonth = next?.let { month(it, locale) }
            if (day != null && nextMonth != null) {
                out += Term.Day(day)
                out += Term.InMonth(nextMonth)
                i += 2
                continue
            }
            if (w in stopWords) dropped += Term.Word(w) else out += Term.Word(w)
            i++
        }
        // "the" alone is still a search for "the".
        return (out.ifEmpty { dropped }).distinct()
    }

    private fun relative(w: String, next: String?): DatePreset? {
        if (next == null) return null
        val unit = next.removeSuffix("s")
        return when (w) {
            "this" -> when (unit) {
                "week" -> DatePreset.THIS_WEEK
                "month" -> DatePreset.THIS_MONTH
                "year" -> DatePreset.THIS_YEAR
                else -> null
            }
            "last", "previous" -> when (unit) {
                "week" -> DatePreset.LAST_WEEK
                "month" -> DatePreset.LAST_MONTH
                "year" -> DatePreset.LAST_YEAR
                else -> null
            }
            else -> null
        }
    }

    private fun month(w: String, locale: Locale): Int? {
        englishMonths[w]?.let { return it }
        if (locale.language == Locale.ENGLISH.language) return null
        return Month.entries.firstOrNull { m ->
            m.getDisplayName(TextStyle.FULL, locale).lowercase(locale) == w ||
                m.getDisplayName(TextStyle.SHORT, locale).lowercase(locale).trimEnd('.') == w
        }?.value
    }

    private fun year(w: String): Int? =
        if (w.length == 4 && w.all { it.isDigit() }) w.toInt().takeIf { it in MIN_YEAR..MAX_YEAR } else null

    private fun day(w: String): Int? =
        ordinal.matchEntire(w)?.groupValues?.get(1)?.toInt()?.takeIf { it in 1..31 }
}

/**
 * The library prepared for fast search: lower-cased names and folders and the local date of every item,
 * computed once per library change (off the main thread). Items are kept newest first. Albums the user made
 * ([build]'s `albums`) add their key and name to each of their photos, so the folder filter and typed words find them.
 *
 * Built in two parts (docs/PERFORMANCE.md, round 4): the library part (the sort and every item's text and day) is kept
 * for the last library list and zone, by identity, so an album edit or coming back to Search only lays the albums'
 * names over it.
 */
class SearchIndex private constructor(
    private val base: Base,
    private val folders: Array<String>,
    /** Index position to the keys of the user's albums the item is in (only items in one). */
    private val albumKeys: Map<Int, List<String>>,
    /** The user's tags and ratings laid over the items, or null when there are none. */
    private val tagging: Tagging? = null,
) {
    val items: List<MediaItem> get() = base.sorted
    val size: Int get() = base.sorted.size
    private val ymd: IntArray get() = base.ymd

    /** Years that have photos, newest first, with how many. */
    fun years(): List<Pair<Int, Int>> {
        val counts = HashMap<Int, Int>()
        for (d in ymd) if (d > 0) counts.merge(d / 10000, 1, Int::plus)
        return counts.entries.sortedByDescending { it.key }.map { it.key to it.value }
    }

    /** The [limit] most recent months that have photos, newest first: (year, month, count). */
    fun months(limit: Int = 12): List<Triple<Int, Int, Int>> {
        val counts = HashMap<Int, Int>()
        for (d in ymd) if (d > 0) counts.merge(d / 100, 1, Int::plus)
        return counts.entries.sortedByDescending { it.key }.take(limit).map { Triple(it.key / 100, it.key % 100, it.value) }
    }

    /** Items whose local day passes [test]. */
    fun count(test: (Int) -> Boolean): Int {
        var n = 0
        for (d in ymd) if (test(d)) n++
        return n
    }

    /** Items whose lower-cased file name contains [q] (already lower-cased). */
    fun countNamesContaining(q: String): Int {
        var n = 0
        for (name in base.names) if (name.contains(q)) n++
        return n
    }

    internal fun name(i: Int) = base.names[i]
    internal fun folder(i: Int) = folders[i]
    internal fun key(i: Int) = base.keys[i]
    internal fun inAlbum(i: Int, wanted: Set<String>): Boolean = albumKeys[i]?.any { it in wanted } == true
    internal fun ymd(i: Int) = ymd[i]
    internal fun isScreenshot(i: Int) = base.screenshot[i]

    /** The id of the tag called [name] (any case), or null when there is none. */
    internal fun tagId(name: String): Long? = tagging?.byName?.get(TagNames.key(TagNames.clean(name)))

    internal fun hasAllTags(i: Int, wanted: LongArray): Boolean {
        val have = tagging?.ids?.get(i) ?: return false
        for (w in wanted) if (have.indexOf(w) < 0) return false
        return true
    }

    internal fun hasAnyTag(i: Int): Boolean = tagging?.ids?.get(i) != null

    internal fun stars(i: Int): Int = tagging?.stars?.get(i)?.toInt() ?: 0

    /** Whether any photo has stars, so the filter sheet offers "Rated 4+" even when no photo has a tag. */
    val anyRated: Boolean by lazy(LazyThreadSafetyMode.NONE) { tagging?.stars?.any { it > 0 } == true }

    /** Each item's tag ids (null for one with none), its stars, and the tag ids by lower-cased name. */
    internal class Tagging(val ids: Array<LongArray?>, val stars: ByteArray, val byName: Map<String, Long>)

    /** The library part: everything that depends only on the items and the zone. */
    private class Base(val source: List<MediaItem>, val zone: ZoneId) {
        val sorted: List<MediaItem> = source.sortedWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id })
        val names: Array<String>
        /** Folder name and path, behind a separator no one types, so a word cannot match across the two. */
        val folders: Array<String>
        val keys: Array<String>
        /** year * 10000 + month * 100 + day in [zone], or 0 when the date is unknown. */
        val ymd: IntArray
        val screenshot: BooleanArray
        val position: Map<Long, Int> by lazy { HashMap<Long, Int>(sorted.size * 2).also { m -> sorted.forEachIndexed { i, item -> m[item.id] = i } } }

        init {
            val n = sorted.size
            names = Array(n) { sorted[it].name.lowercase(Locale.ROOT) }
            folders = Array(n) { "${sorted[it].bucket.lowercase(Locale.ROOT)}\u0000${sorted[it].relativePath.lowercase(Locale.ROOT)}" }
            keys = Array(n) { Albums.keyOf(sorted[it]) }
            ymd = IntArray(n)
            // Neighbours usually share a day: reuse the last conversion while the item stays inside it.
            var dayStart = Long.MAX_VALUE
            var dayEnd = Long.MIN_VALUE
            var dayValue = 0
            for (i in 0 until n) {
                val ms = sorted[i].takenMs
                if (ms <= 0) continue
                if (ms < dayStart || ms >= dayEnd) {
                    val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
                    dayValue = date.year * 10000 + date.monthValue * 100 + date.dayOfMonth
                    val start = date.atStartOfDay(zone)
                    dayStart = start.toInstant().toEpochMilli()
                    dayEnd = start.plusDays(1).toInstant().toEpochMilli()
                }
                ymd[i] = dayValue
            }
            screenshot = BooleanArray(n) { Albums.isScreenshot(sorted[it]) }
        }
    }

    companion object {
        /** The last library part built, kept softly (a few MB for a large library) so memory pressure can drop it. */
        @Volatile private var last: SoftReference<Base>? = null

        /**
         * [albums]: the user's own albums to search too (virtual ones; folders are found by each item's own path).
         * [tags]: the user's tags and ratings, laid over the items so `#beach`, a tag chip, "Rated 4+" and "Has tag" work.
         */
        fun build(
            items: List<MediaItem>,
            zone: ZoneId = ZoneId.systemDefault(),
            albums: List<Album> = emptyList(),
            tags: TagLibrary = TagLibrary.EMPTY,
        ): SearchIndex {
            val base = last?.get()?.takeIf { it.source === items && it.zone == zone } ?: Base(items, zone).also { last = SoftReference(it) }
            val tagging = tagging(base, tags)
            if (albums.isEmpty()) return SearchIndex(base, base.folders, emptyMap(), tagging)
            // Each album's key and its lower-cased name behind the separator, worked out once, in album order.
            val memberOf = LinkedHashMap<Long, MutableList<Pair<String, String>>>()
            for (a in albums) {
                val own = a.key to "\u0000" + a.name.lowercase(Locale.ROOT)
                for (item in a.items) memberOf.getOrPut(item.id) { ArrayList(1) } += own
            }
            val folders = base.folders.copyOf()
            val albumKeys = HashMap<Int, List<String>>(memberOf.size * 2)
            for ((id, own) in memberOf) {
                val i = base.position[id] ?: continue
                albumKeys[i] = own.map { it.first }
                folders[i] = base.folders[i] + own.joinToString("") { it.second }
            }
            return SearchIndex(base, folders, albumKeys, tagging)
        }

        private fun tagging(base: Base, tags: TagLibrary): Tagging? {
            if (tags.isEmpty) return null
            val n = base.sorted.size
            val ids = arrayOfNulls<LongArray>(n)
            val stars = ByteArray(n)
            if (tags.entries.isNotEmpty()) {
                val entries = tags.entriesFor(base.sorted)
                for (i in 0 until n) {
                    val e = entries[i] ?: continue
                    if (e.tagIds.isNotEmpty()) ids[i] = e.tagIds.toLongArray()
                    stars[i] = e.stars.toByte()
                }
            }
            return Tagging(ids, stars, tags.tags.associate { TagNames.key(it.name) to it.id })
        }
    }
}


/** The result orders of design 5.22. */
enum class SearchOrder(val label: String) {
    NEWEST("Newest first"),
    OLDEST("Oldest first"),
    LARGEST("Largest first"),
}

object Search {
    /** "Large" means bigger than this many bytes (5 MB, the same units the app shows sizes in). */
    const val LARGE_BYTES = 5_000_000L

    /**
     * Items matching every term. Words match the file name or the folder; the date terms match the item's local
     * day. NEWEST keeps the index order; OLDEST reverses it with undated items still last; LARGEST puts the biggest
     * files first (newest first among equals). No terms means no results: the screen shows suggestions instead.
     */
    fun run(
        index: SearchIndex,
        terms: List<Term>,
        order: SearchOrder = SearchOrder.NEWEST,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): List<MediaItem> {
        val hits = matches(index, terms, nowMs, zone, locale) ?: return emptyList()
        return when (order) {
            SearchOrder.NEWEST -> hits.map { index.items[it] }
            SearchOrder.OLDEST -> {
                val dated = hits.filter { index.items[it].takenMs > 0 }
                (dated.asReversed() + hits.filter { index.items[it].takenMs <= 0 }).map { index.items[it] }
            }
            // sortedBy is stable: equal sizes stay newest first.
            SearchOrder.LARGEST -> hits.map { index.items[it] }.sortedByDescending { it.sizeBytes }
        }
    }

    /** How many items [run] would return, without building the list (the filter sheet's live count). */
    fun count(index: SearchIndex, terms: List<Term>, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): Int =
        matches(index, terms, nowMs, zone, locale)?.size ?: 0

    /** Index positions (newest first) of the items matching every term, or null for no terms. */
    private fun matches(index: SearchIndex, terms: List<Term>, nowMs: Long, zone: ZoneId, locale: Locale): List<Int>? {
        if (terms.isEmpty()) return null
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        // A `#word` with no tag of that name is only text, as it was before tags: it looks in file and folder names for "#word".
        val tagNames = terms.filterIsInstance<Term.Tag>().map { it.name }
        val tagIds = tagNames.map { index.tagId(it) }
        val words = (terms.filterIsInstance<Term.Word>().map { it.text } + tagNames.filterIndexed { i, _ -> tagIds[i] == null }.map { "#$it" })
            .map { it.lowercase(Locale.ROOT) }.distinct()
        val kinds = terms.filterIsInstance<Term.Kind>().map { it.kind }.toSet()
        // Photos and videos together means both, not neither.
        val photo = MediaKind.PHOTO in kinds && MediaKind.VIDEO !in kinds
        val video = MediaKind.VIDEO in kinds && MediaKind.PHOTO !in kinds
        val screenshot = MediaKind.SCREENSHOT in kinds
        val favorite = MediaKind.FAVORITE in kinds
        val minBytes = (terms.filterIsInstance<Term.MinSize>().map { it.bytes } + if (MediaKind.LARGE in kinds) listOf(LARGE_BYTES) else emptyList()).maxOrNull()
        val years = terms.filterIsInstance<Term.Year>().map { it.year }.toSet()
        val months = terms.filterIsInstance<Term.InMonth>().map { it.month }.toSet()
        val days = terms.filterIsInstance<Term.Day>().map { it.day }.toSet()
        // Typed relative dates are alternatives ("today yesterday"); chosen dates must all hold.
        val ranges = terms.filterIsInstance<Term.Range>().map { DateQuery.matcher(DateFilter.Preset(it.preset), today, locale) }
        val dates = terms.filterIsInstance<Term.Date>().map { DateQuery.matcher(it.filter, today, locale) }
        val folders = terms.filterIsInstance<Term.Folder>().map { it.key }.toSet()
        val anyAlbum = folders.any(VirtualAlbums::isKey)
        val needsDate = years.isNotEmpty() || months.isNotEmpty() || days.isNotEmpty()
        // Tags: every tag that exists must be on the item; ratings and "has a tag" narrow further.
        val existing = tagIds.filterNotNull()
        val wantedTags = if (existing.isEmpty()) null else existing.toLongArray()
        val minStars = terms.filterIsInstance<Term.MinRating>().maxOfOrNull { it.stars } ?: 0
        val anyTag = terms.any { it is Term.AnyTag }

        val hits = ArrayList<Int>()
        for (i in 0 until index.size) {
            val item = index.items[i]
            if (photo && item.isVideo) continue
            if (video && !item.isVideo) continue
            if (screenshot && !index.isScreenshot(i)) continue
            if (favorite && !item.favorite) continue
            if (minBytes != null && item.sizeBytes <= minBytes) continue
            if (folders.isNotEmpty() && index.key(i) !in folders && !(anyAlbum && index.inAlbum(i, folders))) continue
            if (wantedTags != null && !index.hasAllTags(i, wantedTags)) continue
            if (anyTag && !index.hasAnyTag(i)) continue
            if (minStars > 0 && index.stars(i) < minStars) continue
            val d = index.ymd(i)
            if (ranges.isNotEmpty() && ranges.none { it(d) }) continue
            if (dates.isNotEmpty() && !dates.all { it(d) }) continue
            if (needsDate) {
                if (d == 0) continue
                if (years.isNotEmpty() && d / 10000 !in years) continue
                if (months.isNotEmpty() && (d / 100) % 100 !in months) continue
                if (days.isNotEmpty() && d % 100 !in days) continue
            }
            if (words.isNotEmpty()) {
                val name = index.name(i)
                val folder = index.folder(i)
                if (!words.all { name.contains(it) || folder.contains(it) }) continue
            }
            hits += i
        }
        return hits
    }
}

/** A folder (or, [virtual], an album the user made) the suggestion list may offer: its key, the name shown, and how many items it has. */
data class FolderRef(val key: String, val name: String, val count: Int) {
    val virtual: Boolean get() = VirtualAlbums.isKey(key)
}

/** One row of the typing suggestions (design 5.22). Each says what kind of thing it is. */
sealed interface Suggestion {
    val label: String
    val kind: String
    val count: Int

    data class Folder(val key: String, override val label: String, override val count: Int) : Suggestion {
        val virtual: Boolean get() = VirtualAlbums.isKey(key)
        override val kind: String get() = if (virtual) "Album" else "Folder"
    }

    data class Date(val filter: DateFilter, override val count: Int) : Suggestion {
        override val label: String get() = filter.label
        override val kind: String get() = "Date"
    }

    /** Runs the typed text as a search of file names (and folders). */
    data class FileName(val text: String, override val count: Int) : Suggestion {
        override val label: String get() = text
        override val kind: String get() = "File name"
    }

    /** One of the user's tags, with how many photos have it. */
    data class Tag(override val label: String, override val count: Int) : Suggestion {
        override val kind: String get() = "Tag"
    }
}

/** A tag as the Search screen lists it: its name and how many photos in the library have it. */
data class TagRef(val name: String, val count: Int)

object TagRefs {
    /** The tags that at least one of [items] has, most used first (then by name), at most [limit]. */
    fun of(tags: TagLibrary, items: List<MediaItem>, limit: Int = Int.MAX_VALUE): List<TagRef> {
        val counts = tags.counts(items)
        return tags.tags.mapNotNull { t -> counts[t.id]?.takeIf { it > 0 }?.let { TagRef(t.name, it) } }
            .sortedWith(compareByDescending<TagRef> { it.count }.thenBy { TagNames.key(it.name) })
            .take(limit)
    }
}

object Suggestions {
    const val MAX = 6
    private const val MAX_FOLDERS = 3
    private const val MAX_TAGS = 2

    /**
     * Up to [MAX] rows for the typed [text]: folders whose name contains it (those starting with it first), dates it
     * could mean that have photos, then the file names containing it. Only rows with at least one item. Built for
     * every keystroke: a few passes over the index's arrays, no allocation per item.
     */
    fun build(
        text: String,
        index: SearchIndex,
        folders: List<FolderRef>,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        tags: List<TagRef> = emptyList(),
    ): List<Suggestion> {
        val q = text.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val out = ArrayList<Suggestion>(MAX)
        // A leading # asks for tags first; a file name that has the "#word" is still offered after them.
        if (q.startsWith("#")) {
            val names = index.countNamesContaining(q)
            return (tagRows(q.drop(1), tags, MAX) + listOfNotNull(Suggestion.FileName(text.trim(), names).takeIf { names > 0 })).take(MAX)
        }
        folders.asSequence()
            .filter { it.count > 0 && it.name.lowercase(Locale.ROOT).contains(q) }
            .sortedWith(compareByDescending<FolderRef> { it.name.lowercase(Locale.ROOT).startsWith(q) }.thenByDescending { it.count })
            .take(MAX_FOLDERS)
            .forEach { out += Suggestion.Folder(it.key, it.name, it.count) }
        out += tagRows(q, tags, MAX_TAGS)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        for (filter in DateQuery.suggest(q, today, index.years().map { it.first })) {
            val n = index.count(DateQuery.matcher(filter, today, locale))
            if (n > 0) out += Suggestion.Date(filter, n)
        }
        val names = index.countNamesContaining(q)
        if (names > 0) out += Suggestion.FileName(text.trim(), names)
        return out.take(MAX)
    }

    /** Tags whose name is [q], starts with it or contains it (in that order, then the most used), with photos. */
    private fun tagRows(q: String, tags: List<TagRef>, max: Int): List<Suggestion> {
        val needle = TagNames.key(q.trim())
        if (needle.isEmpty()) return emptyList()
        fun rank(t: TagRef): Int {
            val k = TagNames.key(t.name)
            return when {
                k == needle -> 0
                k.startsWith(needle) -> 1
                k.contains(needle) -> 2
                else -> 3
            }
        }
        return tags.filter { it.count > 0 && rank(it) < 3 }
            .sortedWith(compareBy<TagRef> { rank(it) }.thenByDescending { it.count }.thenBy { TagNames.key(it.name) })
            .take(max)
            .map { Suggestion.Tag(it.name, it.count) }
    }
}
