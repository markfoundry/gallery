package com.markfoundry.gallery.actions

import com.markfoundry.gallery.data.MediaItem
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

/** A file opened for random reads; closed after use. */
interface OpenSource : ByteSource, Closeable

/** [ByteSource] over a local file (share copies, temp copies). */
class FileSource(file: File) : OpenSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    override fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || offset >= size || length <= 0) return ByteArray(0)
        val n = minOf(length.toLong(), size - offset).toInt()
        val out = ByteArray(n)
        raf.seek(offset)
        raf.readFully(out)
        return out
    }

    override fun close() = raf.close()
}

/** Writes [patches] into [file] in place and syncs it to disk. */
fun applyPatches(file: File, patches: List<Patch>) {
    RandomAccessFile(file, "rw").use { raf ->
        for (p in patches) {
            raf.seek(p.offset)
            raf.write(p.bytes)
        }
        raf.fd.sync()
    }
}

/** What the share step needs from the phone (MediaStore and the cache), or a fake in tests. */
interface SharePort {
    /** ACCESS_MEDIA_LOCATION is granted: [open] and [copy] give the original bytes, location included. */
    val canReadLocation: Boolean

    /** The bytes that would be shared (the original when [canReadLocation], else the system's redacted copy). */
    fun open(item: MediaItem): OpenSource?

    /** Copies the same bytes as [open] into [to]. */
    fun copy(item: MediaItem, to: File): Boolean

    /** A second opinion on the copy from the platform's own reader (ExifInterface, MediaMetadataRetriever). */
    fun platformSaysNoLocation(item: MediaItem, copy: File): Boolean = true

    /** Free space for share copies. */
    fun freeBytes(): Long = Long.MAX_VALUE
}

/** How one shared item went for its location. */
enum class ShareLocation {
    /** "Remove location" is off: shared as it is. */
    UNTOUCHED,

    /** Read through: there was no location to remove; the original is shared. */
    NONE,

    /** A copy without location is shared. */
    REMOVED,

    /** Could not be removed (format not read, damaged, no space): shared as it is, and the user is told. */
    KEPT,
}

/** One item ready to share: [copy] when a copy without location goes out instead of the original. */
class Prepared(val item: MediaItem, val copy: File?, val location: ShareLocation)

/**
 * Decides, per item, what "Remove location when sharing" sends (review P1 #5). Off the main thread. A copy is only
 * made when there is something to remove, so most photos without a location go out as they are; a copy counts as
 * stripped only after the copy itself was read again and found clean (by [LocationStrip] and the platform).
 * Without ACCESS_MEDIA_LOCATION the app reads the system's redacted bytes and cannot tell what the original holds,
 * so it always shares a copy of what it read. Each preparer (one share) writes into its own folder under [dir], so
 * sharing an item again, or cancelling that share, never touches a copy another app may still be reading.
 */
class SharePreparer(private val port: SharePort, private val dir: File) {
    private val folder by lazy { File(dir, "${System.currentTimeMillis()}-${RUNS.incrementAndGet()}") }

    fun prepare(item: MediaItem, strip: Boolean): Prepared {
        if (!strip) return Prepared(item, null, ShareLocation.UNTOUCHED)
        val plan = try {
            port.open(item)?.use { LocationStrip.plan(it) }
        } catch (_: Exception) {
            null
        } ?: return Prepared(item, null, ShareLocation.KEPT)
        return when (plan) {
            is StripPlan.Unsupported -> Prepared(item, null, ShareLocation.KEPT)
            StripPlan.Clean -> if (port.canReadLocation) Prepared(item, null, ShareLocation.NONE) else copyStripped(item, emptyList())
            is StripPlan.Strip -> copyStripped(item, plan.patches)
        }
    }

    private fun copyStripped(item: MediaItem, patches: List<Patch>): Prepared {
        if (item.sizeBytes > 0 && item.sizeBytes + MARGIN > port.freeBytes()) return Prepared(item, null, ShareLocation.KEPT)
        folder.mkdirs()
        val file = File(folder, "${item.id}-${safeName(item.name)}")
        val ok = try {
            port.copy(item, file) && strippedClean(file, patches) { port.platformSaysNoLocation(item, it) }
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            file.delete()
            return Prepared(item, null, ShareLocation.KEPT)
        }
        return Prepared(item, file, ShareLocation.REMOVED)
    }

    /** Deletes share copies older than a day (the receiving app has read them by then), and the folders left empty. */
    fun cleanOld(nowMs: Long) = cleanOld(dir, nowMs)

    companion object {
        const val DAY_MS = 86_400_000L
        private val RUNS = AtomicLong()

        /** Room left on the disk after a copy. */
        const val MARGIN = 64L * 1024 * 1024

        fun safeName(name: String): String = name.replace(Regex("""[/\\\u0000]"""), "_").ifEmpty { "item" }

        /**
         * The share folder's rule, for every copy in [dir] whoever made it: a file over a day old goes, at any depth (a send from the Cloud library
         * keeps each file in a folder of its own), and so does a folder left empty.
         */
        fun cleanOld(dir: File, nowMs: Long) {
            for (f in dir.listFiles().orEmpty()) {
                if (f.isDirectory) {
                    // A folder that is empty before this pass touched it may be one a share made a moment ago and has not written into yet (the
                    // rule also runs when the app comes to the front): it goes only once it is itself a day old.
                    val wasEmpty = f.list().isNullOrEmpty()
                    cleanOld(f, nowMs)
                    if (f.list().isNullOrEmpty() && (!wasEmpty || nowMs - f.lastModified() > DAY_MS)) f.delete()
                } else if (nowMs - f.lastModified() > DAY_MS) {
                    f.delete()
                }
            }
        }

        /**
         * [patches] written into [file] (a copy made to share, never an original), then the copy read again: true only when it holds no location by
         * [LocationStrip]'s reading and by the platform's own ([platformClean]).
         */
        fun strippedClean(file: File, patches: List<Patch>, platformClean: (File) -> Boolean): Boolean {
            if (patches.isNotEmpty()) applyPatches(file, patches)
            return FileSource(file).use { LocationStrip.isClean(it) } && platformClean(file)
        }

        /**
         * "Remove location when sharing" for a copy that is already the app's own ([file], whole and original: a send from the Cloud library): the
         * location is taken out of it in place. [ShareLocation.KEPT] when it could not be (a format not read, a check that did not pass).
         */
        fun stripCopy(file: File, platformClean: (File) -> Boolean): ShareLocation = try {
            when (val plan = FileSource(file).use { LocationStrip.plan(it) }) {
                is StripPlan.Unsupported -> ShareLocation.KEPT
                StripPlan.Clean -> ShareLocation.NONE
                is StripPlan.Strip -> if (strippedClean(file, plan.patches, platformClean)) ShareLocation.REMOVED else ShareLocation.KEPT
            }
        } catch (_: Exception) {
            ShareLocation.KEPT
        }
    }
}

/** The one line the user reads about locations after a share (design 5.6, review P1 #5). */
object ShareText {
    fun note(prepared: List<Prepared>): String? = noteOf(prepared.map { it.location to it.item.isVideo })

    /** [note] for items that are not the phone's own: how each went, and whether it is a video. */
    fun noteOf(went: List<Pair<ShareLocation, Boolean>>): String? {
        val kept = went.count { it.first == ShareLocation.KEPT }
        val removed = went.count { it.first == ShareLocation.REMOVED }
        return when {
            kept > 0 -> if (kept == 1) "Location kept on 1 item" else "Location kept on $kept items"
            removed > 0 -> {
                val photos = went.filter { it.first == ShareLocation.REMOVED }.all { !it.second }
                val noun = if (photos) "photo" else "item"
                if (removed == 1) "Location removed from 1 $noun" else "Location removed from $removed ${noun}s"
            }
            else -> null
        }
    }
}
