package com.markfoundry.gallery.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

data class ResolvedDate(val millis: Long, val source: DateSource)

/**
 * MediaStore leaves DATE_TAKEN empty for many files (screenshots, downloads, chat apps).
 * Order: DATE_TAKEN, a date in the file name, DATE_MODIFIED, DATE_ADDED. Dates before 1990 or
 * more than a day in the future are ignored.
 */
object DateResolver {
    private const val MIN_MS = 631_152_000_000L // 1990-01-01
    private const val DAY_MS = 86_400_000L

    // IMG_20240115_123456, PXL_20240115_123456789, Screenshot_20240115-123456, VID_20240115_123456
    private val compact = Regex("""(?<!\d)((?:19[89]|20[0-4])\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])[_\- T]?([01]\d|2[0-3])([0-5]\d)([0-5]\d)""")

    // Screenshot_2024-01-15-12-34-56, 2024-01-15 12.34.56
    private val dashed = Regex("""(?<!\d)((?:19[89]|20[0-4])\d)[-_.](0[1-9]|1[0-2])[-_.](0[1-9]|[12]\d|3[01])[-_ T.]([01]\d|2[0-3])[-_.]([0-5]\d)[-_.]([0-5]\d)""")

    // IMG-20240115-WA0001 (date only)
    private val dateOnly = Regex("""(?<!\d)((?:19[89]|20[0-4])\d)(0[1-9]|1[0-2])(0[1-9]|[12]\d|3[01])(?!\d)""")

    // 1705312345678.jpg (13-digit epoch ms)
    private val epochMs = Regex("""(?<!\d)(1\d{12})(?!\d)""")

    fun resolve(
        takenMs: Long,
        name: String,
        modifiedSec: Long,
        addedSec: Long,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): ResolvedDate {
        fun ok(ms: Long) = ms in MIN_MS..(nowMs + DAY_MS)
        if (ok(takenMs)) return ResolvedDate(takenMs, DateSource.TAKEN)
        fromName(name, zone)?.takeIf { ok(it) }?.let { return ResolvedDate(it, DateSource.FILENAME) }
        (modifiedSec * 1000).takeIf { ok(it) }?.let { return ResolvedDate(it, DateSource.MODIFIED) }
        (addedSec * 1000).takeIf { ok(it) }?.let { return ResolvedDate(it, DateSource.ADDED) }
        return ResolvedDate(0, DateSource.UNKNOWN)
    }

    fun fromName(name: String, zone: ZoneId): Long? {
        for (re in listOf(compact, dashed)) {
            val m = re.find(name) ?: continue
            val (y, mo, d, h, mi, s) = m.destructured
            return try {
                LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
                    .atZone(zone).toInstant().toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
        dateOnly.find(name)?.let { m ->
            val (y, mo, d) = m.destructured
            return try {
                LocalDate.of(y.toInt(), mo.toInt(), d.toInt()).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
            } catch (_: Exception) {
                null
            }
        }
        return epochMs.find(name)?.value?.toLongOrNull()
    }
}
