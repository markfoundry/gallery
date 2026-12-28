package com.markfoundry.gallery.backup.cloud.library

import android.content.Context
import java.io.File

/**
 * Where the cloud library keeps its caches on this phone, and the free space they are measured against (design 3.2 and 3.3): the sealed thumbnails
 * in `cache/cloud-thumbs`, what is open now in `cache/cloud-open`. The screens make their [ThumbStore] and [CloudOriginals] here, so both measure
 * the volume the files go to.
 */
object CloudCaches {
    fun thumbsRoot(context: Context): File = File(context.applicationContext.cacheDir, ThumbStore.DIR)

    fun openRoot(context: Context): File = File(context.applicationContext.cacheDir, ChunkCache.DIR)

    /** The cache folder's free space now: the cache folder always exists (a folder under it may not yet, and would say 0). */
    fun freeBytes(context: Context): () -> Long {
        val dir = context.applicationContext.cacheDir
        return { dir.usableSpace }
    }

    fun thumbs(context: Context, reader: CloudReader): ThumbStore = ThumbStore(reader, thumbsRoot(context), freeBytes = freeBytes(context))

    fun originals(context: Context, reader: CloudReader, sizeOf: (String) -> Long?): CloudOriginals = CloudOriginals(reader, openRoot(context), sizeOf, freeBytes(context))

    /** App start: what a killed process left open goes, on a thread of its own ([ChunkCache.sweepOnce] never deletes what is opened since). */
    fun sweepAtStart(context: Context) {
        val root = openRoot(context)
        Thread({ ChunkCache.sweepOnce(root) }, "cloud-open-sweep").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }.start()
    }

    /** Stop using, a new destination: every kept thumbnail and everything open goes. Blocking. */
    fun forget(context: Context) {
        ThumbStore.forget(thumbsRoot(context))
        ChunkCache.sweep(openRoot(context))
    }
}
