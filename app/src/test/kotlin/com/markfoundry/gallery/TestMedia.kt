package com.markfoundry.gallery

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem

/** A synthetic library item for tests; only what a test sets matters. */
fun testItem(
    id: Long,
    takenMs: Long = 1_700_000_000_000L - id * 60_000L,
    name: String = "IMG_$id.jpg",
    sizeBytes: Long = id * 1_000,
    width: Int = 4000,
    height: Int = 3000,
    addedSec: Long = takenMs / 1000,
    modifiedSec: Long = takenMs / 1000,
    isVideo: Boolean = false,
) = MediaItem(
    id = id, isVideo = isVideo, mime = if (isVideo) "video/mp4" else "image/jpeg", name = name, takenMs = takenMs,
    dateSource = if (takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = sizeBytes, width = width, height = height,
    durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false, addedSec = addedSec, modifiedSec = modifiedSec,
)

/** [n] items newest first, about three hours apart (so a 50k library spans ~17 years), with mixed shapes. */
fun syntheticLibrary(n: Int, newestMs: Long = 1_798_000_000_000L): List<MediaItem> = List(n) { i ->
    val id = (n - i).toLong()
    testItem(
        id = id,
        takenMs = newestMs - i * 10_800_000L,
        name = "IMG_${(id * 7919) % 100_000}.jpg",
        sizeBytes = (id * 104_729) % 12_000_000,
        width = if (i % 3 == 0) 3000 else 4000,
        height = if (i % 3 == 0) 4000 else 3000,
    )
}

/** Runs [block] once to warm the JIT, then returns the best of [runs] timings in ms. */
inline fun bestTimeMs(runs: Int = 3, block: () -> Unit): Long {
    block()
    var best = Long.MAX_VALUE
    repeat(runs) {
        val t = System.nanoTime()
        block()
        best = minOf(best, (System.nanoTime() - t) / 1_000_000)
    }
    return best
}
