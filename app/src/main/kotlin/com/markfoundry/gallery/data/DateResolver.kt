package com.markfoundry.gallery.data

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

data class ResolvedDate(val millis: Long, val source: DateSource)

/**
 * A date found in a file name, kept as the name says it: a wall-clock time with no zone yet ([local]: [ms] is that
 * wall clock read as UTC), or an instant (a 13-digit epoch name). The library index stores it, so a later time zone
 * gives the same answer as reading the name again.
 */
data class NameDate(val ms: Long, val local: Boolean) {
    fun at(zone: ZoneId): Long = if (local) DateResolver.wallClockAt(ms, zone) else ms
}

/** Whether a photo's EXIF DateTimeOriginal was read: not yet, read with no usable date, or found. */
enum class ExifState { UNCHECKED, NONE, FOUND }

/**
 * A photo's EXIF DateTimeOriginal: the camera's wall clock ([localMs], read as UTC) and, when the file says, its offset
 * from UTC (OffsetTimeOriginal). Without an offset the time is read in the phone's zone, as file-name dates are.
 */
data class ExifDate(val state: ExifState, val localMs: Long = 0, val offsetMinutes: Int? = null) {
    fun at(zone: ZoneId): Long? = when {
        state != ExifState.FOUND -> null
        offsetMinutes != null -> localMs - offsetMinutes * 60_000L
        else -> DateResolver.wallClockAt(localMs, zone)
    }

    companion object {
        val UNCHECKED = ExifDate(ExifState.UNCHECKED)
        val NONE = ExifDate(ExifState.NONE)
    }
}

/**
 * MediaStore leaves DATE_TAKEN empty for many files (screenshots, downloads, chat apps, and photos copied from another
 * device without an offset in their EXIF: MediaStore then cannot place the camera's wall clock in time).
 * Order: a date the user set in Photos ([DateOverrides], never written to the file), DATE_TAKEN, a date in the file
 * name, EXIF DateTimeOriginal (read later by the library index, only for files with neither: see [LibraryIndex]),
 * DATE_MODIFIED, DATE_ADDED. Dates the file has are ignored before 1990 or more than a day in the future; a date the
 * user set only before 1970 or more than a day ahead ([settable]). A date from EXIF counts as [DateSource.TAKEN]: it is
 * the camera's own capture time.
 */
object DateResolver {
    /**
     * Bump when the file-name rules below change: the library index stores parsed name dates and rebuilds when this
     * differs from the version it was built with.
     */
    const val NAME_RULES_VERSION = 1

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
        setMs: Long? = null,
        setEstimated: Boolean = false,
    ): ResolvedDate = resolve(takenMs, nameDate(name), null, modifiedSec, addedSec, nowMs, zone, setMs, setEstimated)

    /**
     * As [resolve], from a name already parsed with [nameDate] and, when read, the photo's EXIF date. [setMs]: the date
     * the user set in Photos for this file, if any; [setEstimated]: it was shifted from an estimate
     * ([DateSource.SET_ESTIMATE]).
     */
    fun resolve(
        takenMs: Long,
        name: NameDate?,
        exif: ExifDate?,
        modifiedSec: Long,
        addedSec: Long,
        nowMs: Long,
        zone: ZoneId,
        setMs: Long? = null,
        setEstimated: Boolean = false,
    ): ResolvedDate {
        if (setMs != null && settable(setMs, nowMs)) return ResolvedDate(setMs, if (setEstimated) DateSource.SET_ESTIMATE else DateSource.SET)
        if (usable(takenMs, nowMs)) return ResolvedDate(takenMs, DateSource.TAKEN)
        name?.at(zone)?.takeIf { usable(it, nowMs) }?.let { return ResolvedDate(it, DateSource.FILENAME) }
        exif?.at(zone)?.takeIf { usable(it, nowMs) }?.let { return ResolvedDate(it, DateSource.TAKEN) }
        (modifiedSec * 1000).takeIf { usable(it, nowMs) }?.let { return ResolvedDate(it, DateSource.MODIFIED) }
        (addedSec * 1000).takeIf { usable(it, nowMs) }?.let { return ResolvedDate(it, DateSource.ADDED) }
        return ResolvedDate(0, DateSource.UNKNOWN)
    }

    /** A capture time worth showing: from 1990 to a day from now. */
    fun usable(ms: Long, nowMs: Long): Boolean = ms in MIN_MS..(nowMs + DAY_MS)

    /**
     * A date the user may set: after 1970 (every screen reads 0 or less as "no date") and at most a day from now. Older
     * than [usable] allows, for scanned prints.
     */
    fun settable(ms: Long, nowMs: Long): Boolean = ms in 1..(nowMs + DAY_MS)

    fun fromName(name: String, zone: ZoneId): Long? = nameDate(name)?.at(zone)

    /** The date in [name], before any time zone is applied (the first rule that matches decides, as in [fromName]). */
    fun nameDate(name: String): NameDate? {
        for (re in listOf(compact, dashed)) {
            val m = re.find(name) ?: continue
            val (y, mo, d, h, mi, s) = m.destructured
            return try {
                NameDate(LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt()).wallClockMs(), local = true)
            } catch (_: Exception) {
                null
            }
        }
        dateOnly.find(name)?.let { m ->
            val (y, mo, d) = m.destructured
            return try {
                NameDate(LocalDate.of(y.toInt(), mo.toInt(), d.toInt()).atTime(12, 0).wallClockMs(), local = true)
            } catch (_: Exception) {
                null
            }
        }
        return epochMs.find(name)?.value?.toLongOrNull()?.let { NameDate(it, local = false) }
    }

    /** A wall-clock time kept as UTC milliseconds, placed in [zone]. */
    fun wallClockAt(wallMs: Long, zone: ZoneId): Long {
        val local = LocalDateTime.ofEpochSecond(Math.floorDiv(wallMs, 1000L), (Math.floorMod(wallMs, 1000L) * 1_000_000).toInt(), ZoneOffset.UTC)
        return local.atZone(zone).toInstant().toEpochMilli()
    }

    internal fun LocalDateTime.wallClockMs(): Long = toInstant(ZoneOffset.UTC).toEpochMilli()
}
