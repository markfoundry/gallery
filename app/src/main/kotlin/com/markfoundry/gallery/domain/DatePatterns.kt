package com.markfoundry.gallery.domain

import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The dates and times the screens show, each as an ICU skeleton ("MMMEd") the phone turns into its own order and
 * punctuation ("Thu, 24 Dec" in en-GB, "Thu, Dec 24" in en-US). [reference] is the pattern used when the phone cannot
 * say (unit tests on the JVM, a pattern `java.time` does not read): day first, English.
 */
enum class DateSkeleton(val skeleton: String, val reference: String) {
    /** Thu, 24 Dec */
    WEEKDAY_DAY_MONTH("MMMEd", "EEE, d MMM"),

    /** Thu, 24 Dec 2026 */
    WEEKDAY_DAY_MONTH_YEAR("yMMMEd", "EEE, d MMM yyyy"),

    /** 24 Dec */
    DAY_MONTH("MMMd", "d MMM"),

    /** 24 Dec 2026 */
    DAY_MONTH_YEAR("yMMMd", "d MMM yyyy"),

    /** 24 Dec 26 (the Dot style of another year) */
    DAY_MONTH_SHORT_YEAR("yyMMMd", "d MMM yy"),

    /** 24 December */
    DAY_MONTH_LONG("MMMMd", "d MMMM"),

    /** 24 December 2026 */
    DAY_MONTH_YEAR_LONG("yMMMMd", "d MMMM yyyy"),

    /** Thursday, 24 December */
    WEEKDAY_DAY_MONTH_LONG("MMMMEEEEd", "EEEE, d MMMM"),

    /** Thursday, 24 December 2026 */
    WEEKDAY_DAY_MONTH_YEAR_LONG("yMMMMEEEEd", "EEEE, d MMMM yyyy"),

    /** Dec 2026 */
    MONTH_YEAR("yMMM", "MMM yyyy"),

    /** December 2026 */
    MONTH_YEAR_LONG("yMMMM", "MMMM yyyy"),

    /** December */
    MONTH_LONG("MMMM", "LLLL"),

    /** Thu */
    WEEKDAY("EEE", "EEE"),

    /** Thursday */
    WEEKDAY_LONG("EEEE", "EEEE"),

    /** 18:42 (the phone shows a 24 hour clock) */
    CLOCK_24("Hm", "HH:mm"),

    /** 6:42 pm (the phone shows a 12 hour clock) */
    CLOCK_12("hm", "h:mm a"),
}

/**
 * Where every date and time the user reads gets its order: the phone's own pattern for the language and region
 * ([resolver], installed by the app at start from `DateFormat.getBestDateTimePattern`), and the clock's 12 or 24 hours
 * from the phone's setting (`DateFormat.is24HourFormat`, passed in by the screen). Kept free of Android so the
 * texts can be tested on the JVM with a fixed [Resolver].
 */
object DatePatterns {
    /** The phone's pattern for [skeleton] in [locale], or null when it has none. */
    fun interface Resolver {
        fun pattern(skeleton: String, locale: Locale): String?
    }

    private data class Key(val skeleton: DateSkeleton, val locale: Locale)

    /**
     * What has been worked out for the current [resolver]: asking the phone for a pattern (ICU) and reading it into a formatter
     * cost far more than a grid tile's label, which asks for the same few skeletons thousands of times (core-13 review).
     */
    private class Cache {
        val patterns = ConcurrentHashMap<Key, String>()
        val formatters = ConcurrentHashMap<Key, DateTimeFormatter>()
    }

    @Volatile
    private var cache = Cache()

    @Volatile
    private var installed: Resolver? = null

    /**
     * The phone's patterns. Setting it forgets every pattern and formatter made with the old one (a new resolver means another
     * phone, or another test's table).
     */
    var resolver: Resolver?
        get() = installed
        set(value) {
            installed = value
            cache = Cache()
        }

    /** The clock's skeleton: the phone's 12 or 24 hour setting, never the locale's own habit. */
    fun clock(is24Hour: Boolean): DateSkeleton = if (is24Hour) DateSkeleton.CLOCK_24 else DateSkeleton.CLOCK_12

    /**
     * The formatter for [skeleton] in [locale]: one per pair, shared (a [DateTimeFormatter] is immutable and safe to share), so
     * a label built for every tile does not ask the phone or parse a pattern again.
     */
    fun formatter(skeleton: DateSkeleton, locale: Locale): DateTimeFormatter {
        // The cache is read first: a resolver set while this runs takes a new one, and what is made here goes to the old one.
        val current = cache
        val key = Key(skeleton, locale)
        return current.formatters[key] ?: DateTimeFormatter.ofPattern(pattern(current, key), locale).let { current.formatters.putIfAbsent(key, it) ?: it }
    }

    fun clock(is24Hour: Boolean, locale: Locale): DateTimeFormatter = formatter(clock(is24Hour), locale)

    /** True when [locale] writes the day before the month ("24 Dec"), false for "Dec 24": it decides how a range is shortened. */
    fun dayFirst(locale: Locale): Boolean {
        val letters = pattern(DateSkeleton.DAY_MONTH, locale).replace(QUOTED, "")
        val day = letters.indexOf('d')
        val month = letters.indexOfFirst { it == 'M' || it == 'L' }
        return day < 0 || month < 0 || day < month
    }

    /** The phone's pattern for [skeleton], or [DateSkeleton.reference] when it has none or `java.time` cannot read it. */
    internal fun pattern(skeleton: DateSkeleton, locale: Locale): String = pattern(cache, Key(skeleton, locale))

    private fun pattern(current: Cache, key: Key): String = current.patterns[key] ?: resolve(key).let { current.patterns.putIfAbsent(key, it) ?: it }

    private fun resolve(key: Key): String {
        val best = runCatching { installed?.pattern(key.skeleton.skeleton, key.locale) }.getOrNull()
            // A no-break space before AM or PM (newer ICU) stays a plain space: the Dot font and TalkBack read it the same.
            ?.replace('\u202f', ' ')?.replace('\u00a0', ' ')
            ?.takeIf { it.isNotBlank() && runCatching { DateTimeFormatter.ofPattern(it, key.locale) }.isSuccess }
        return best ?: key.skeleton.reference
    }

    private val QUOTED = Regex("'[^']*'")

    /** Runs [block] with [fixed] as the phone's resolver, then puts the old one back (tests). */
    fun <T> with(fixed: Resolver?, block: () -> T): T {
        val before = resolver
        resolver = fixed
        try {
            return block()
        } finally {
            resolver = before
        }
    }
}
