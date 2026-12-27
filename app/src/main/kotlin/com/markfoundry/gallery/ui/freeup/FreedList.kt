package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.FreeUpRecord
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** One row of the Freed up list: the file's name and what is known of it now. */
data class FreedRow(val name: String, val detail: String)

/** The items freed in one month, newest month first. */
data class FreedMonth(val title: String, val line: String, val rows: List<FreedRow>)

/** The Freed up list (design 2.3, screen 6): what left this phone, by month, from the free-up store's own record. */
object FreedList {
    /** The first and the last time a copy of these was checked (a record with no check says nothing), or null. */
    fun checked(freed: List<FreeUpRecord>): LongRange? {
        val times = freed.map { it.verifiedAt }.filter { it > 0 }
        return if (times.isEmpty()) null else times.min()..times.max()
    }

    fun months(freed: List<FreeUpRecord>, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): List<FreedMonth> {
        fun monthOf(r: FreeUpRecord) = Instant.ofEpochMilli(r.freedAt).atZone(zone).let { it.year * 12 + it.monthValue }
        return freed.sortedByDescending { it.freedAt }.groupBy(::monthOf).entries.sortedByDescending { it.key }.map { (_, items) ->
            FreedMonth(
                title = FreeUpText.month(items.first().freedAt, zone, locale),
                line = FreeUpText.monthLine(items.size, items.sumOf { it.sizeBytes }, locale),
                rows = items.map { FreedRow(it.name, FreeUpText.freedRow(it.sizeBytes, it.freedAt, zone, locale)) },
            )
        }
    }
}
