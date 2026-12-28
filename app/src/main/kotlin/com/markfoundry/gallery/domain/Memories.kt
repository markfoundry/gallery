package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.time.LocalDate
import java.time.Month
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

enum class MemoryKind { DAY, ON_THIS_DAY, TRIP, SEASON }

/**
 * One memory (design 5.37): a recent day, the same day in an earlier year, a trip, or a season's highlights.
 *
 * [id] is stable across reloads and safe in a route (`day-2026-12-24`, `otd-2025-12-24`, `trip-2026-12-19`,
 * `season-2025-winter`). [items] are in story order, oldest first; [cover] is one of them. The texts are final copy:
 * [subtitle] for the Memories screen cards, [shortSubtitle] for the 118 dp strip cards, [detailLine] under the hero,
 * [note] an optional extra line there (a trip's distance from home), [spoken] and [stripSpoken] for TalkBack.
 */
data class Memory(
    val id: String,
    val kind: MemoryKind,
    val title: String,
    val subtitle: String,
    val shortSubtitle: String,
    val detailLine: String,
    val spoken: String,
    val stripSpoken: String,
    val items: List<MediaItem>,
    val cover: MediaItem,
    val startDay: Long,
    val endDay: Long,
    val note: String? = null,
)

/**
 * Everything the strip and the Memories screen show. Every list leaves out what the user hid; [hidden] lists those,
 * for the restore page. [strip] follows 5.37: Today, the newest trip of the last 30 days, the newest "On this day",
 * then the recent days, at most [Memories.STRIP_MAX] cards ("See all" is not counted).
 */
data class MemoryBook(
    val onThisDay: List<Memory>,
    val recentDays: List<Memory>,
    val trips: List<Memory>,
    val hidden: List<Memory>,
    val strip: List<Memory>,
) {
    val isEmpty: Boolean get() = onThisDay.isEmpty() && recentDays.isEmpty() && trips.isEmpty()

    fun find(id: String): Memory? =
        onThisDay.firstOrNull { it.id == id } ?: recentDays.firstOrNull { it.id == id } ?: trips.firstOrNull { it.id == id }
            ?: hidden.firstOrNull { it.id == id }

    companion object {
        val EMPTY = MemoryBook(emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/**
 * The memories a user hid and the covers they chose, kept in the app's own small file (never in AppSettings).
 * [hidden] keeps the order of hiding; the oldest drop off past [MAX_HIDDEN].
 */
data class MemoryPrefs(val hidden: Set<String> = emptySet(), val covers: Map<String, Long> = emptyMap()) {
    fun hide(id: String): MemoryPrefs = copy(hidden = (hidden.filter { it != id } + id).takeLast(MAX_HIDDEN).toCollection(LinkedHashSet()))

    fun unhide(id: String): MemoryPrefs = copy(hidden = hidden - id)

    fun withCover(id: String, itemId: Long): MemoryPrefs =
        copy(covers = (covers.filterKeys { it != id }.toList() + (id to itemId)).takeLast(MAX_COVERS).toMap())

    fun toJson(): String = JSONObject()
        .put("v", 1)
        .put("hidden", JSONArray(hidden.toList()))
        .put("covers", JSONObject().apply { covers.forEach { (k, v) -> put(k, v) } })
        .toString()

    companion object {
        const val MAX_HIDDEN = 500
        const val MAX_COVERS = 500

        /** Never throws: a missing or damaged file is an empty one. */
        fun fromJson(text: String?): MemoryPrefs {
            if (text.isNullOrBlank()) return MemoryPrefs()
            return runCatching {
                val o = JSONObject(text)
                val hidden = LinkedHashSet<String>()
                o.optJSONArray("hidden")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() }?.let(hidden::add) }
                val covers = LinkedHashMap<String, Long>()
                o.optJSONObject("covers")?.let { c -> c.keys().forEach { k -> c.optLong(k, -1L).takeIf { it >= 0 }?.let { covers[k] = it } } }
                MemoryPrefs(hidden, covers)
            }.getOrDefault(MemoryPrefs())
        }
    }
}

/**
 * The "best photo" score: deterministic and explainable, no ML. Higher is better.
 * - Favourite: +2 (the user already said so).
 * - Resolution: up to +1, on a log scale that saturates at 12 MP.
 * - Detail: up to +0.4 for bytes per pixel (a sharp, detailed photo compresses less than a blurry or flat one), with
 *   HEIF and AVIF expected to be about half the size of a JPEG.
 * - Shape: -0.5 for panoramas and very tall crops (over 2.4:1), which crop badly into a cover.
 * - Video: -0.3 (a still thumbnail of a video is rarely its best moment).
 * - A camera date: +0.1.
 */
object Highlights {
    /** Shots this close together in the same folder are one burst; only its best one is picked. */
    const val BURST_GAP_MS = 2_000L

    private const val SATURATE_MP = 12.0
    private const val WIDE = 2.4

    fun score(item: MediaItem): Double {
        val pixels = item.width.toLong() * item.height
        var s = 0.0
        if (item.favorite) s += 2.0
        if (pixels > 0) {
            val mp = pixels / 1_000_000.0
            s += min(1.0, ln(1 + mp) / ln(1 + SATURATE_MP))
            val expected = if (item.mime.contains("heif") || item.mime.contains("heic") || item.mime.contains("avif")) 0.25 else 0.5
            s += 0.4 * min(1.0, item.sizeBytes.toDouble() / pixels / expected)
            val long = max(item.width, item.height).toDouble()
            val short = min(item.width, item.height).coerceAtLeast(1).toDouble()
            if (long / short > WIDE) s -= 0.5
        }
        if (item.isVideo) s -= 0.3
        if (item.dateSource == DateSource.TAKEN || item.dateSource == DateSource.SET) s += 0.1
        return s
    }

    /** Best first; equal scores fall back to the newer id, so the order never depends on the input order. */
    val ranking: Comparator<MediaItem> = compareByDescending<MediaItem> { score(it) }.thenByDescending { it.id }

    /**
     * One item per burst (the best of it), oldest first. A burst is a chain of shots of one kind in one folder, each
     * within [BURST_GAP_MS] of the one before; a shot in another folder in between does not break it.
     */
    fun dedupeBursts(items: List<MediaItem>): List<MediaItem> {
        val out = ArrayList<MediaItem>(items.size)
        for (group in items.groupBy { it.bucket to it.isVideo }.values) {
            val sorted = group.sortedWith(Memories.chronological)
            var best = sorted[0]
            for (i in 1 until sorted.size) {
                val cur = sorted[i]
                if (cur.takenMs - sorted[i - 1].takenMs <= BURST_GAP_MS) {
                    if (ranking.compare(cur, best) < 0) best = cur
                } else {
                    out += best
                    best = cur
                }
            }
            out += best
        }
        out.sortWith(Memories.chronological)
        return out
    }

    /**
     * Up to [count] highlights spread over the time the items cover, oldest first: bursts are folded, the span is cut
     * into [count] equal slots and the best of each slot is taken; slots without items leave room for the next best
     * overall. Photos are preferred to videos when there are enough photos.
     */
    fun pick(items: List<MediaItem>, count: Int): List<MediaItem> {
        if (count <= 0 || items.isEmpty()) return emptyList()
        val unique = dedupeBursts(items)
        val photos = unique.filterNot { it.isVideo }
        val pool = if (photos.size >= count) photos else unique
        if (pool.size <= count) return pool
        val first = pool.first().takenMs
        val span = (pool.last().takenMs - first).coerceAtLeast(1)
        val bestPerSlot = arrayOfNulls<MediaItem>(count)
        for (item in pool) {
            val slot = ((item.takenMs - first) * count / (span + 1)).toInt().coerceIn(0, count - 1)
            val current = bestPerSlot[slot]
            if (current == null || ranking.compare(item, current) < 0) bestPerSlot[slot] = item
        }
        val chosen = bestPerSlot.filterNotNull().toMutableSet()
        if (chosen.size < count) {
            pool.sortedWith(ranking).asSequence().filter { it !in chosen }.take(count - chosen.size).forEach { chosen += it }
        }
        return chosen.sortedWith(Memories.chronological)
    }

    /** The cover: the user's choice when it is still part of [items], else the best photo (or the best item). */
    fun cover(items: List<MediaItem>, chosenId: Long? = null): MediaItem {
        require(items.isNotEmpty()) { "a memory has items" }
        if (chosenId != null) items.firstOrNull { it.id == chosenId }?.let { return it }
        val photos = items.filterNot { it.isVideo }
        return (photos.ifEmpty { items }).minWith(ranking)
    }
}

/** Seasons by meteorological months; [southern] swaps them for the southern hemisphere. */
enum class Season(val label: String) { WINTER("Winter"), SPRING("Spring"), SUMMER("Summer"), AUTUMN("Autumn") }

/**
 * Builds the memories (design 5.37) from the library, newest first as the shell holds it. Pure and fast: one pass
 * over 50,000 items, with epoch-day maths instead of a date object per item. Screenshots and undated items are never
 * memories; "On this day" and trips also leave out items whose date is only a file time (copied or downloaded), so a
 * folder copied in one afternoon is not an anniversary.
 */
object Memories {
    /** Cards in "Recent days". */
    const val RECENT_DAYS = 7

    /** A recent day is at most this many days old. */
    const val RECENT_WINDOW_DAYS = 30

    /** A trip joins the strip when it ended within this many days. */
    const val STRIP_TRIP_DAYS = 30
    const val STRIP_MAX = 8

    /** A season needs this many photos with a camera date to have highlights. */
    const val SEASON_MIN_PHOTOS = 20
    const val SEASON_PICKS = 24

    /** Oldest first, id breaking ties. */
    val chronological: Comparator<MediaItem> = compareBy<MediaItem> { it.takenMs }.thenBy { it.id }

    fun isMemorable(item: MediaItem): Boolean = item.takenMs > 0 && !Albums.isScreenshot(item)

    /** A date from the camera, the file name or the user, not from when the file was copied, saved or changed. */
    fun hasReliableDate(item: MediaItem): Boolean =
        item.dateSource == DateSource.TAKEN || item.dateSource == DateSource.FILENAME || item.dateSource == DateSource.SET

    fun build(
        items: List<MediaItem>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        trips: List<Trip> = emptyList(),
        prefs: MemoryPrefs = MemoryPrefs(),
    ): MemoryBook {
        val clock = DayClock(zone)
        val today = clock.day(nowMs)
        val text = MemoryText(locale, LocalDate.ofEpochDay(today))
        val targets = anniversaryTargets(LocalDate.ofEpochDay(today))
        val byYear = HashMap<Int, ArrayList<MediaItem>>()
        val recent = HashMap<Long, ArrayList<MediaItem>>()
        val oldestRecent = today - (RECENT_WINDOW_DAYS - 1)
        for (item in items) {
            if (!isMemorable(item)) continue
            val day = clock.day(item.takenMs)
            if (day in oldestRecent..today) recent.getOrPut(day) { ArrayList() }.add(item)
            if (targets.isNotEmpty() && day < today && hasReliableDate(item)) {
                targets[day]?.let { year -> byYear.getOrPut(year) { ArrayList() }.add(item) }
            }
        }

        val all = ArrayList<Memory>()
        recent.keys.sortedDescending().take(RECENT_DAYS).forEach { day -> all += dayMemory(day, recent.getValue(day), text, prefs) }
        byYear.keys.sortedDescending().forEach { year -> all += onThisDayMemory(year, byYear.getValue(year), text, prefs, clock) }
        trips.forEach { all += tripMemory(it, text, prefs) }

        val visible = all.filterNot { it.id in prefs.hidden }
        val days = visible.filter { it.kind == MemoryKind.DAY }
        val anniversaries = visible.filter { it.kind == MemoryKind.ON_THIS_DAY }
        val tripList = visible.filter { it.kind == MemoryKind.TRIP }
        return MemoryBook(
            onThisDay = anniversaries,
            recentDays = days,
            trips = tripList,
            hidden = all.filter { it.id in prefs.hidden },
            strip = strip(today, days, anniversaries, tripList),
        )
    }

    /** 5.37: Today (if any), the newest trip that ended in the last 30 days, the newest "On this day", then recent days. */
    internal fun strip(today: Long, days: List<Memory>, anniversaries: List<Memory>, trips: List<Memory>): List<Memory> {
        val out = LinkedHashMap<String, Memory>()
        days.firstOrNull { it.startDay == today }?.let { out[it.id] = it }
        trips.firstOrNull { it.endDay >= today - STRIP_TRIP_DAYS }?.let { out[it.id] = it }
        anniversaries.firstOrNull()?.let { out[it.id] = it }
        for (d in days) {
            if (out.size >= STRIP_MAX) break
            out.putIfAbsent(d.id, d)
        }
        return out.values.take(STRIP_MAX)
    }

    /**
     * A memory by [id] even when it is not in the book any more (a day that is no longer recent, a link kept from
     * the strip): days and anniversaries are rebuilt from the library, trips looked up in [trips]. Null when nothing
     * is left of it.
     */
    fun resolve(
        id: String,
        items: List<MediaItem>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        trips: List<Trip> = emptyList(),
        prefs: MemoryPrefs = MemoryPrefs(),
    ): Memory? {
        val clock = DayClock(zone)
        val text = MemoryText(locale, LocalDate.ofEpochDay(clock.day(nowMs)))
        trips.firstOrNull { it.id == id }?.let { return tripMemory(it, text, prefs) }
        val (kind, date) = parseId(id) ?: return null
        val day = date.toEpochDay()
        val reliable = kind == MemoryKind.ON_THIS_DAY
        val chosen = items.filter { isMemorable(it) && (!reliable || hasReliableDate(it)) && clock.day(it.takenMs) == day }
        if (chosen.isEmpty()) return null
        return when (kind) {
            MemoryKind.DAY -> dayMemory(day, chosen, text, prefs)
            MemoryKind.ON_THIS_DAY -> onThisDayMemory(date.year, chosen, text, prefs, clock)
            else -> null
        }
    }

    /** `day-2026-12-24` and `otd-2025-12-24` to their kind and date; anything else is null. */
    internal fun parseId(id: String): Pair<MemoryKind, LocalDate>? {
        val kind = when (id.substringBefore('-')) {
            "day" -> MemoryKind.DAY
            "otd" -> MemoryKind.ON_THIS_DAY
            else -> return null
        }
        val date = runCatching { LocalDate.parse(id.substringAfter('-')) }.getOrNull() ?: return null
        return kind to date
    }

    /**
     * Epoch day to year for every earlier year's "this day". On 28 Feb of a year without 29 Feb, the 29 Feb of
     * earlier leap years joins that year's 28 Feb; on 29 Feb only earlier 29 Febs count.
     */
    internal fun anniversaryTargets(today: LocalDate, earliestYear: Int = 1970): HashMap<Long, Int> {
        val out = HashMap<Long, Int>()
        val leapCatchUp = today.month == Month.FEBRUARY && today.dayOfMonth == 28 && !today.isLeapYear
        for (year in earliestYear until today.year) {
            val date = runCatching { today.withYear(year) }.getOrNull() ?: continue
            // withYear clamps 29 Feb to 28 Feb in a common year: that is not "this day".
            if (date.dayOfMonth != today.dayOfMonth) continue
            out[date.toEpochDay()] = year
            if (leapCatchUp && LocalDate.of(year, 1, 1).isLeapYear) out[LocalDate.of(year, 2, 29).toEpochDay()] = year
        }
        return out
    }

    private fun dayMemory(day: Long, items: List<MediaItem>, text: MemoryText, prefs: MemoryPrefs): Memory {
        val date = LocalDate.ofEpochDay(day)
        val id = "day-$date"
        val sorted = items.sortedWith(chronological)
        val count = SizeFormat.items(sorted.size, text.locale)
        val title = text.recentTitle(date)
        // An older day is titled by its date: the long date is then the title, said once ("21 December, 1 item").
        val dated = text.titleIsDate(date)
        return Memory(
            id = id,
            kind = MemoryKind.DAY,
            title = title,
            subtitle = count,
            shortSubtitle = count,
            detailLine = "${text.date(date)}, $count",
            spoken = if (dated) "${text.longDate(date)}, $count" else "$title, ${text.longDate(date)}, $count",
            stripSpoken = "Memory: " + if (dated) "${text.longDate(date, yearIfOther = true)}, $count" else "$title, ${text.longDate(date, yearIfOther = true)}, $count",
            items = sorted,
            cover = Highlights.cover(sorted, prefs.covers[id]),
            startDay = day,
            endDay = day,
        )
    }

    /**
     * The same day in [year]. Its span comes from its items: one day, or 28 to 29 Feb for a leap-day catch-up. The id
     * names its first day, so it stays the same every year.
     */
    private fun onThisDayMemory(year: Int, items: List<MediaItem>, text: MemoryText, prefs: MemoryPrefs, clock: DayClock): Memory {
        val sorted = items.sortedWith(chronological)
        val first = LocalDate.ofEpochDay(clock.day(sorted.first().takenMs))
        val last = LocalDate.ofEpochDay(clock.day(sorted.last().takenMs))
        val id = "otd-$first"
        val count = SizeFormat.items(sorted.size, text.locale)
        val ago = text.today.year - year
        val title = if (ago == 1) "1 year ago" else "$ago years ago"
        val span = text.range(first, last)
        val longSpan = text.longRange(first, last)
        return Memory(
            id = id,
            kind = MemoryKind.ON_THIS_DAY,
            title = title,
            subtitle = "$span, $count",
            shortSubtitle = span,
            detailLine = "$span, $count",
            spoken = "On this day, $title, $longSpan, $count",
            stripSpoken = "Memory: $title, $longSpan, $count",
            items = sorted,
            cover = Highlights.cover(sorted, prefs.covers[id]),
            startDay = first.toEpochDay(),
            endDay = last.toEpochDay(),
        )
    }

    private fun tripMemory(trip: Trip, text: MemoryText, prefs: MemoryPrefs): Memory {
        val start = LocalDate.ofEpochDay(trip.startDay)
        val end = LocalDate.ofEpochDay(trip.endDay)
        val count = SizeFormat.items(trip.items.size, text.locale)
        val title = trip.name ?: Trips.fallbackTitle(trip)
        val range = text.range(start, end)
        return Memory(
            id = trip.id,
            kind = MemoryKind.TRIP,
            title = title,
            subtitle = "$range, $count",
            shortSubtitle = text.range(start, end, yearIfOther = true),
            detailLine = "$range, $count",
            spoken = "Trip, $title, ${text.longRange(start, end)}, $count",
            stripSpoken = "Memory: $title, ${text.longRange(start, end, yearIfOther = true)}, $count",
            items = trip.items,
            cover = Highlights.cover(trip.items, prefs.covers[trip.id]),
            startDay = trip.startDay,
            endDay = trip.endDay,
            note = "About ${SizeFormat.count(trip.distanceKm, text.locale)} km from home",
        )
    }

    /** The season [date] falls in, and the year it is named after (December belongs to the next winter's year). */
    fun seasonOf(date: LocalDate, southern: Boolean = false): Pair<Season, Int> {
        val north = when (date.monthValue) {
            12, 1, 2 -> Season.WINTER
            3, 4, 5 -> Season.SPRING
            6, 7, 8 -> Season.SUMMER
            else -> Season.AUTUMN
        }
        val season = if (!southern) north else Season.entries[(north.ordinal + 2) % 4]
        val year = if (date.monthValue <= 2) date.year - 1 else date.year
        return season to year
    }

    /**
     * Season highlights, newest first: for every season that has ended and has at least [SEASON_MIN_PHOTOS] photos
     * with a camera date, up to [SEASON_PICKS] picks spread over it ([Highlights.pick]). Built and tested for a later
     * "Highlights" row; v1 does not show it (design 5.37 has three sections). [southern] comes from the home latitude.
     */
    fun seasons(
        items: List<MediaItem>,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        southern: Boolean = false,
        prefs: MemoryPrefs = MemoryPrefs(),
    ): List<Memory> {
        val clock = DayClock(zone)
        val todayDay = clock.day(nowMs)
        val today = LocalDate.ofEpochDay(todayDay)
        val current = seasonOf(today, southern)
        val groups = HashMap<Pair<Season, Int>, ArrayList<MediaItem>>()
        var lastDay = Long.MIN_VALUE
        var lastKey: Pair<Season, Int>? = null
        for (item in items) {
            if (!isMemorable(item) || !hasReliableDate(item) || item.isVideo) continue
            val day = clock.day(item.takenMs)
            // Items arrive newest first: reuse the last season while the day does not change.
            val key = if (day == lastDay && lastKey != null) lastKey else seasonOf(LocalDate.ofEpochDay(day), southern)
            lastDay = day
            lastKey = key
            if (key == current || day > todayDay) continue
            groups.getOrPut(key) { ArrayList() }.add(item)
        }
        val text = MemoryText(locale, today)
        return groups.entries
            .filter { it.value.size >= SEASON_MIN_PHOTOS }
            .sortedWith(compareByDescending<Map.Entry<Pair<Season, Int>, List<MediaItem>>> { it.key.second }.thenByDescending { seasonStart(it.key.first, southern) })
            .map { (key, list) ->
                val (season, year) = key
                val id = "season-$year-${season.name.lowercase(Locale.ROOT)}"
                val picks = Highlights.pick(list, SEASON_PICKS)
                val title = "${season.label} $year"
                val first = LocalDate.ofEpochDay(clock.day(picks.first().takenMs))
                val last = LocalDate.ofEpochDay(clock.day(picks.last().takenMs))
                val count = SizeFormat.items(picks.size, locale)
                Memory(
                    id = id,
                    kind = MemoryKind.SEASON,
                    title = title,
                    subtitle = "${text.range(first, last)}, $count",
                    shortSubtitle = count,
                    detailLine = "${text.range(first, last)}, $count",
                    spoken = "Highlights, $title, $count",
                    stripSpoken = "Memory: $title, $count",
                    items = picks,
                    cover = Highlights.cover(picks, prefs.covers[id]),
                    startDay = first.toEpochDay(),
                    endDay = last.toEpochDay(),
                )
            }
            .filterNot { it.id in prefs.hidden }
    }

    /** Month the season starts in, for ordering seasons within a year (winter of a year starts in its December). */
    private fun seasonStart(season: Season, southern: Boolean): Int {
        val north = if (!southern) season else Season.entries[(season.ordinal + 2) % 4]
        return when (north) {
            Season.SPRING -> 3
            Season.SUMMER -> 6
            Season.AUTUMN -> 9
            Season.WINTER -> 12
        }
    }
}

/** The design's date copy (5.37), for one [today]: "Today", "Tuesday", "24 Dec 2025", "19 to 21 Dec 2026". */
internal class MemoryText(val locale: Locale, val today: LocalDate) {
    private val dayMonth = DatePatterns.formatter(DateSkeleton.DAY_MONTH, locale)
    private val dayMonthYear = DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR, locale)
    private val weekday = DatePatterns.formatter(DateSkeleton.WEEKDAY_LONG, locale)
    private val longDayMonth = DatePatterns.formatter(DateSkeleton.DAY_MONTH_LONG, locale)
    private val longDayMonthYear = DatePatterns.formatter(DateSkeleton.DAY_MONTH_YEAR_LONG, locale)
    private val dayFirst = DatePatterns.dayFirst(locale)

    /** "Today", "Yesterday", "Tuesday" within the week (the date is the line under it), then "22 Nov" (and the year when it is not this one). */
    fun recentTitle(date: LocalDate): String {
        val ago = today.toEpochDay() - date.toEpochDay()
        return when {
            ago == 0L -> "Today"
            ago == 1L -> "Yesterday"
            ago in 2..6 -> weekday.format(date)
            date.year == today.year -> dayMonth.format(date)
            else -> dayMonthYear.format(date)
        }
    }

    /** True when [recentTitle] is the date itself, so nothing else needs to say it. */
    fun titleIsDate(date: LocalDate): Boolean = today.toEpochDay() - date.toEpochDay() !in 0..6

    fun date(date: LocalDate): String = dayMonthYear.format(date)

    fun longDate(date: LocalDate, yearIfOther: Boolean = false): String =
        if (yearIfOther && date.year == today.year) longDayMonth.format(date) else longDayMonthYear.format(date)

    /** "19 to 21 Dec 2026", "30 Nov to 2 Dec 2026", "30 Dec 2025 to 2 Jan 2026"; [yearIfOther] drops this year's. */
    fun range(start: LocalDate, end: LocalDate, yearIfOther: Boolean = false): String =
        range(start, end, yearIfOther, dayMonth, dayMonthYear)

    fun longRange(start: LocalDate, end: LocalDate, yearIfOther: Boolean = false): String =
        range(start, end, yearIfOther, longDayMonth, longDayMonthYear)

    private fun range(start: LocalDate, end: LocalDate, yearIfOther: Boolean, noYear: DateTimeFormatter, withYear: DateTimeFormatter): String {
        val dropYear = yearIfOther && start.year == today.year && end.year == today.year
        if (start == end) return if (dropYear) noYear.format(start) else withYear.format(start)
        val tail = if (dropYear) noYear.format(end) else withYear.format(end)
        val head = when {
            start.year != end.year -> withYear.format(start)
            start.month != end.month -> noYear.format(start)
            // "19 to 21 Dec 2026" where the day comes first; where the month does ("Dec 19 to Dec 21, 2026") the day alone would not read.
            dayFirst -> start.dayOfMonth.toString()
            else -> noYear.format(start)
        }
        return "$head to $tail"
    }
}
