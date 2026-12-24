package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.MediaItem
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

/** What kind of item a keyword or filter chip asks for. */
enum class MediaKind(val label: String) {
    PHOTO("Photos"),
    VIDEO("Videos"),
    SCREENSHOT("Screenshots"),
    FAVORITE("Favorites"),
    LARGE("Large files"),
}

/** Date words that depend on today ("last month"). Resolved with [Search.bounds] at search time. */
enum class DatePreset(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    THIS_WEEK("This week"),
    LAST_WEEK("Last week"),
    THIS_MONTH("This month"),
    LAST_MONTH("Last month"),
    THIS_YEAR("This year"),
    LAST_YEAR("Last year"),
}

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

    /** One device folder, by album key. */
    data class Folder(val key: String, val name: String) : Term {
        override val label: String get() = name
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

    private val token = Regex("\"([^\"]*)\"?|[^\\s,;]+")
    private val ordinal = Regex("^(\\d{1,2})(st|nd|rd|th)?$")

    private data class Token(val text: String, val quoted: Boolean)

    fun parse(text: String, locale: Locale = Locale.getDefault()): List<Term> {
        val tokens = token.findAll(text.lowercase(Locale.ROOT)).map { m ->
            val quoted = m.groups[1]
            if (quoted != null) Token(quoted.value.trim(), true) else Token(m.value.trim('.', '!', '?', '(', ')'), false)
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
 * computed once per library change (off the main thread). Items are kept newest first.
 */
class SearchIndex private constructor(
    val items: List<MediaItem>,
    private val names: Array<String>,
    private val folders: Array<String>,
    private val keys: Array<String>,
    /** year * 10000 + month * 100 + day in the index's zone, or 0 when the date is unknown. */
    private val ymd: IntArray,
    private val screenshot: BooleanArray,
) {
    val size: Int get() = items.size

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

    internal fun name(i: Int) = names[i]
    internal fun folder(i: Int) = folders[i]
    internal fun key(i: Int) = keys[i]
    internal fun ymd(i: Int) = ymd[i]
    internal fun isScreenshot(i: Int) = screenshot[i]

    companion object {
        fun build(items: List<MediaItem>, zone: ZoneId = ZoneId.systemDefault()): SearchIndex {
            val sorted = items.sortedWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id })
            val n = sorted.size
            val names = Array(n) { sorted[it].name.lowercase(Locale.ROOT) }
            // A separator no one types, so a word cannot match across the folder name and the path.
            val folders = Array(n) { "${sorted[it].bucket.lowercase(Locale.ROOT)}\u0000${sorted[it].relativePath.lowercase(Locale.ROOT)}" }
            val keys = Array(n) { Albums.keyOf(sorted[it]) }
            val ymd = IntArray(n)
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
            val screenshot = BooleanArray(n) { Albums.isScreenshot(sorted[it]) }
            return SearchIndex(sorted, names, folders, keys, ymd, screenshot)
        }
    }
}

enum class SearchOrder(val label: String) { NEWEST("Newest"), BEST("Best match") }

object Search {
    /** "Large" means bigger than this many bytes (5 MB, the same units the app shows sizes in). */
    const val LARGE_BYTES = 5_000_000L

    /** Start (inclusive) and end (exclusive) of a relative date, in epoch ms. */
    fun bounds(preset: DatePreset, nowMs: Long, zone: ZoneId, locale: Locale): LongRange {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val firstDay: DayOfWeek = WeekFields.of(locale).firstDayOfWeek
        val week = today.with(TemporalAdjusters.previousOrSame(firstDay))
        val month = today.withDayOfMonth(1)
        val year = today.withDayOfYear(1)
        val (from, to) = when (preset) {
            DatePreset.TODAY -> today to today.plusDays(1)
            DatePreset.YESTERDAY -> today.minusDays(1) to today
            DatePreset.THIS_WEEK -> week to week.plusWeeks(1)
            DatePreset.LAST_WEEK -> week.minusWeeks(1) to week
            DatePreset.THIS_MONTH -> month to month.plusMonths(1)
            DatePreset.LAST_MONTH -> month.minusMonths(1) to month
            DatePreset.THIS_YEAR -> year to year.plusYears(1)
            DatePreset.LAST_YEAR -> year.minusYears(1) to year
        }
        return ms(from, zone) until ms(to, zone)
    }

    private fun ms(date: LocalDate, zone: ZoneId) = date.atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * Items matching every term. NEWEST keeps the newest first; BEST ranks file-name hits above folder hits
     * (exact name, then name start, then a word in the name, then anywhere), newest first among equals.
     * No terms means no results: the screen shows suggestions instead.
     */
    fun run(
        index: SearchIndex,
        terms: List<Term>,
        order: SearchOrder = SearchOrder.NEWEST,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): List<MediaItem> {
        if (terms.isEmpty()) return emptyList()
        val words = terms.filterIsInstance<Term.Word>().map { it.text.lowercase(Locale.ROOT) }.distinct()
        val kinds = terms.filterIsInstance<Term.Kind>().map { it.kind }.toSet()
        // Photos and videos together means both, not neither.
        val photo = MediaKind.PHOTO in kinds && MediaKind.VIDEO !in kinds
        val video = MediaKind.VIDEO in kinds && MediaKind.PHOTO !in kinds
        val screenshot = MediaKind.SCREENSHOT in kinds
        val favorite = MediaKind.FAVORITE in kinds
        val large = MediaKind.LARGE in kinds
        val years = terms.filterIsInstance<Term.Year>().map { it.year }.toSet()
        val months = terms.filterIsInstance<Term.InMonth>().map { it.month }.toSet()
        val days = terms.filterIsInstance<Term.Day>().map { it.day }.toSet()
        val ranges = terms.filterIsInstance<Term.Range>().map { bounds(it.preset, nowMs, zone, locale) }.distinct()
        val folders = terms.filterIsInstance<Term.Folder>().map { it.key }.toSet()
        val needsDate = years.isNotEmpty() || months.isNotEmpty() || days.isNotEmpty()

        val hits = ArrayList<Int>()
        for (i in 0 until index.size) {
            val item = index.items[i]
            if (photo && item.isVideo) continue
            if (video && !item.isVideo) continue
            if (screenshot && !index.isScreenshot(i)) continue
            if (favorite && !item.favorite) continue
            if (large && item.sizeBytes <= LARGE_BYTES) continue
            if (folders.isNotEmpty() && index.key(i) !in folders) continue
            if (ranges.isNotEmpty()) {
                val t = item.takenMs
                if (t <= 0 || ranges.none { t in it }) continue
            }
            if (needsDate) {
                val d = index.ymd(i)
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
        if (order == SearchOrder.NEWEST || words.isEmpty()) return hits.map { index.items[it] }
        val scores = IntArray(hits.size) { k -> score(index, hits[k], words) }
        // sortedBy is stable: equal scores stay newest first.
        return hits.indices.sortedByDescending { scores[it] }.map { index.items[hits[it]] }
    }

    internal fun score(index: SearchIndex, i: Int, words: List<String>): Int {
        val name = index.name(i)
        val stem = name.substringBeforeLast('.')
        val bucket = index.folder(i).substringBefore('\u0000')
        var total = 0
        for (w in words) {
            total += when {
                stem == w -> 100
                name.startsWith(w) -> 60
                atWordStart(name, w) -> 40
                name.contains(w) -> 25
                bucket == w -> 20
                bucket.startsWith(w) || atWordStart(bucket, w) -> 12
                else -> 5
            }
        }
        return total
    }

    private fun atWordStart(text: String, w: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(w, from)
            if (at < 0) return false
            if (at == 0 || !text[at - 1].isLetterOrDigit()) return true
            from = at + 1
        }
    }
}

/** The filter chips under the search bar. Photos and videos exclude each other; the rest combine. */
data class SearchFilters(
    val kinds: Set<MediaKind> = emptySet(),
    val date: DatePreset? = null,
    /** An album key, or null for every folder. */
    val folder: String? = null,
) {
    val active: Boolean get() = kinds.isNotEmpty() || date != null || folder != null

    fun toggle(kind: MediaKind): SearchFilters {
        if (kind in kinds) return copy(kinds = kinds - kind)
        val other = when (kind) {
            MediaKind.PHOTO -> MediaKind.VIDEO
            MediaKind.VIDEO -> MediaKind.PHOTO
            else -> null
        }
        return copy(kinds = kinds - setOfNotNull(other) + kind)
    }

    /** Picking the selected date again clears it. */
    fun toggle(preset: DatePreset): SearchFilters = copy(date = if (date == preset) null else preset)

    /** [folderName] gives the label for the folder term. */
    fun terms(folderName: (String) -> String = { it }): List<Term> = buildList {
        MediaKind.entries.filter { it in kinds }.forEach { add(Term.Kind(it)) }
        date?.let { add(Term.Range(it)) }
        folder?.let { add(Term.Folder(it, folderName(it))) }
    }
}
