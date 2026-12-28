package com.markfoundry.gallery.domain

import java.util.Locale

/**
 * What a phone answers to `DateFormat.getBestDateTimePattern` for the skeletons the screens use, written out for a few
 * locales so the JVM can check the order. The tables are the shape of ICU's answers (not a copy of them): en-GB puts
 * the day first, en-US the month, de-DE adds the dots after the day and month.
 */
object PhonePatterns {
    private val gb = mapOf(
        "MMMEd" to "EEE, d MMM", "yMMMEd" to "EEE, d MMM y", "MMMd" to "d MMM", "yMMMd" to "d MMM y", "yyMMMd" to "d MMM yy",
        "MMMMd" to "d MMMM", "yMMMMd" to "d MMMM y", "MMMMEEEEd" to "EEEE, d MMMM", "yMMMMEEEEd" to "EEEE, d MMMM y",
        "yMMM" to "MMM y", "yMMMM" to "MMMM y", "MMMM" to "LLLL", "EEE" to "ccc", "EEEE" to "cccc", "Hm" to "HH:mm", "hm" to "h:mm a",
    )
    private val us = gb + mapOf(
        "MMMEd" to "EEE, MMM d", "yMMMEd" to "EEE, MMM d, y", "MMMd" to "MMM d", "yMMMd" to "MMM d, y", "yyMMMd" to "MMM d, yy",
        "MMMMd" to "MMMM d", "yMMMMd" to "MMMM d, y", "MMMMEEEEd" to "EEEE, MMMM d", "yMMMMEEEEd" to "EEEE, MMMM d, y",
    )
    private val de = gb + mapOf(
        "MMMEd" to "E, d. MMM", "yMMMEd" to "E, d. MMM y", "MMMd" to "d. MMM", "yMMMd" to "d. MMM y", "yyMMMd" to "d. MMM yy",
        "MMMMd" to "d. MMMM", "yMMMMd" to "d. MMMM y", "MMMMEEEEd" to "EEEE, d. MMMM", "yMMMMEEEEd" to "EEEE, d. MMMM y",
    )

    val resolver = DatePatterns.Resolver { skeleton, locale ->
        when (locale.language to locale.country) {
            "en" to "US", "en" to "" -> us
            "de" to "DE" -> de
            else -> gb
        }[skeleton]
    }

    /** Runs [block] as a phone that answers with [resolver]. */
    fun <T> phone(block: () -> T): T = DatePatterns.with(resolver, block)

    val EN_US: Locale = Locale.US
    val EN_GB: Locale = Locale.UK
    val DE: Locale = Locale.GERMANY
}
