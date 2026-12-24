package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.time.LocalDateTime
import java.time.ZoneId

/** Test data for memories and trips: Thursday 24 Dec 2026 in Bengaluru. */
object MemoryFixtures {
    val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    val now: Long = ms(2026, 12, 24, 18)

    val bengaluru = GeoPoint(12.9716, 77.5946)
    /** Madikeri, Coorg: about 210 km from Bengaluru. */
    val coorg = GeoPoint(12.4244, 75.7382)
    /** Panaji, Goa: about 480 km away. */
    val goa = GeoPoint(15.4909, 73.8278)
    /** Mysuru: about 130 km away. */
    val mysuru = GeoPoint(12.2958, 76.6394)

    fun ms(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0, s: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()

    fun item(
        id: Long,
        takenMs: Long,
        source: DateSource = DateSource.TAKEN,
        bucket: String = "Camera",
        path: String = "DCIM/Camera/",
        video: Boolean = false,
        favorite: Boolean = false,
        width: Int = 4000,
        height: Int = 3000,
        size: Long = 3_000_000,
        mime: String = if (video) "video/mp4" else "image/jpeg",
    ) = MediaItem(
        id = id, isVideo = video, mime = mime, name = "IMG_$id.jpg", takenMs = takenMs,
        dateSource = source, sizeBytes = size, width = width, height = height, durationMs = 0,
        bucket = bucket, relativePath = path, favorite = favorite, addedSec = takenMs / 1000, modifiedSec = takenMs / 1000,
    )

    /** Newest first, the way the shell holds the library. */
    fun library(vararg items: MediaItem): List<MediaItem> = items.sortedWith(compareByDescending<MediaItem> { it.takenMs }.thenByDescending { it.id })

    /** Locations by id, for `Trips.detect`. */
    class Places {
        private val at = HashMap<Long, GeoPoint>()
        operator fun set(id: Long, p: GeoPoint) {
            at[id] = p
        }
        val locate: (MediaItem) -> GeoPoint? = { at[it.id] }
    }
}
