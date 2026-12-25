package com.markfoundry.gallery.data

import com.markfoundry.gallery.domain.TextNorm
import com.markfoundry.gallery.domain.TextSnapshot
import com.markfoundry.gallery.ml.PhotoMarker

/**
 * What the Live Text index knows about one photo at one [version] (the photo's modified time): the [raw] text found in it
 * ("" when it was looked at and holds none, so it is not looked at again), how many [lines] that is, and [failed] when the
 * photo could not be read. [norm] is [raw] folded for searching ([TextNorm]), made once when the record is made.
 */
class TextRecord(val photoId: Long, val version: Long, val raw: String, val lines: Int, val failed: Boolean = false) {
    val norm: String = if (raw.isEmpty()) "" else TextNorm.fold(raw)
}

/** How many photos the index has looked at, and how many of those hold text. */
data class TextCounts(val scanned: Int, val withText: Int)

/**
 * The text index on disk: one row per photo (docs/LIVE-TEXT.md). Implemented by [SqliteTextIndexStore]; the scanner and the
 * search run against this interface, so they are tested with a map. Every call may block: never on the main thread.
 */
interface TextIndexStore {
    /** One marker per photo the index has looked at: its version, how many lines it held, and whether it could be read. */
    fun markers(): Map<Long, PhotoMarker>

    /** Since when (epoch ms) each photo has been out of sight, for the forget grace ([com.markfoundry.gallery.ml.ForgetGuard]). */
    fun missingSince(): Map<Long, Long>

    /** Adds or replaces these rows in one transaction; a stored photo is in sight again. */
    fun put(records: List<TextRecord>)

    fun forget(ids: Collection<Long>)

    /** Sets exactly these out-of-sight marks and clears every other one. */
    fun setMissing(since: Map<Long, Long>)

    /** The folded text of every photo that holds some, for a search. */
    fun snapshot(): TextSnapshot

    /** The original text of these photos (for the excerpt under a result). */
    fun raw(ids: Collection<Long>): Map<Long, String>

    fun counts(): TextCounts

    /** Deletes every row and the file. */
    fun clear()

    fun sizeBytes(): Long
}
