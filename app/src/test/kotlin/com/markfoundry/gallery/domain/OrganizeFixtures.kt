package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.time.LocalDateTime
import java.time.ZoneId

/** Shared test data for albums, trash and search tests. */
object OrganizeFixtures {
    val zone: ZoneId = ZoneId.of("Asia/Kolkata")

    /** Thursday 24 Dec 2026, 12:00 in [zone]. */
    val now: Long = ms(2026, 12, 24)

    fun ms(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    fun item(
        id: Long,
        takenMs: Long = now,
        name: String = "IMG_$id.jpg",
        bucket: String = "Camera",
        path: String = "DCIM/Camera/",
        video: Boolean = false,
        favorite: Boolean = false,
        size: Long = 1_000_000,
        addedSec: Long = 0,
        expiresSec: Long = 0,
    ) = MediaItem(
        id = id, isVideo = video, mime = if (video) "video/mp4" else "image/jpeg", name = name, takenMs = takenMs,
        dateSource = if (takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = size, width = 1, height = 1,
        durationMs = 0, bucket = bucket, relativePath = path, favorite = favorite, expiresSec = expiresSec, addedSec = addedSec,
    )
}
