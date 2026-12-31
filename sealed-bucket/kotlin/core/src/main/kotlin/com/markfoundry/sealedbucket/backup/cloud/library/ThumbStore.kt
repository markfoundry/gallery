package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.S3Error
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * The library's thumbnails (design section 3.2): `t/<id>` is fetched only for a tile on screen, opened **in memory only** with this phone's key, and
 * only then kept **sealed, byte for byte as fetched**, in `cache/cloud-thumbs/<stamp>/<id>`, so a later visit (or an offline one) opens it without a
 * request. The folder is trimmed to [capBytes] by [CachePolicy.thumbsToEvict]: the least recently used first, and those **taken in the last 7 days
 * last**, so scrolling through the last week again costs no read (docs/CLOUD_BACKUP.md section 13.9). A copy of the last week keeps its date beside it
 * (`recent`: ids and dates only), so a later process, which has no list yet when it trims, knows it too. Nothing new is kept when the phone has under
 * [MIN_FREE_BYTES] free. A thumbnail that does not open (a changed byte, another object's bytes, one too big to be ours) is "damaged" and never kept; a
 * 404 is "none" for the rest of the visit. Requests go in at most [LANES] at once ([METERED_LANES] on mobile data, once allowed). Plain bytes never
 * touch the disk.
 */
@SealedBucketInternal
class ThumbStore(
    private val reader: CloudReader,
    /** `cache/cloud-thumbs`: one folder per stamp under it (another key or place: another folder, removed at first use). */
    private val root: File,
    private val capBytes: Long = CAP_BYTES,
    /** The phone's free space now (the cache folder's volume; a folder that does not exist yet says 0, so this is the caller's to give). */
    private val freeBytes: () -> Long,
    private val now: () -> Long = System::currentTimeMillis,
    /** The date taken of an id when the list is at hand (the screens' rows); null: not known now (it counts as not of the last week). */
    private val takenOf: (String) -> Long? = { null },
    /** The phone's own files ([PhoneCopies]); none: nothing is on the phone. */
    private val phone: LocalCopies? = null,
    private val log: CoreLog = CoreLog.None,
) : ThumbSource {
    private val dir = File(root, reader.stamp)
    private val none: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val lanes = Semaphore(LANES)
    private val meteredLanes = Semaphore(METERED_LANES)
    private val kept = AtomicLong(-1)

    /** Kept copies of the last week, with their date taken (what `recent` holds). */
    private val recent = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override suspend fun jpeg(id: String, allowMetered: Boolean): ThumbResult = withContext(Dispatchers.IO) {
        // An id is a file name here: only an id's own form is ever used as one (or sent).
        val raw = CloudKeys.fromHex(id)?.takeIf { it.size == CloudFormat.ID_BYTES && id.length == 2 * CloudFormat.ID_BYTES } ?: return@withContext ThumbResult.None
        if (reader.closed) return@withContext ThumbResult.Unavailable(OpenWhy.CLOSED)
        prepare()
        saved(id, raw)?.let { return@withContext it }
        if (id in none) return@withContext ThumbResult.None
        reader.gate(allowMetered)?.let { return@withContext ThumbResult.Unavailable(it) }
        val metered = reader.link() == Link.METERED
        lanes.withPermit {
            if (metered) meteredLanes.withPermit { fetch(id, raw) } else fetch(id, raw)
        }
    }

    /** The same file on this phone: its address, with no request (an id's own form only). */
    override suspend fun onPhone(id: String): String? {
        val p = phone ?: return null
        if (!isId(id)) return null
        return withContext(Dispatchers.IO) { p.uriOf(id) }
    }

    /** The kept copy of [id], opened; null when there is none (or it did not open, and is removed so the bucket is asked again). */
    private fun saved(id: String, raw: ByteArray): ThumbResult? {
        val file = File(dir, id)
        val sealed = try {
            if (!file.isFile || file.length() > MAX_SEALED) return null
            file.readBytes()
        } catch (_: IOException) {
            return null
        }
        return try {
            val plain = reader.openSmall(CloudFormat.KIND_THUMB, raw, sealed)
            val at = now()
            file.setLastModified(at)
            noteDate(id, at)
            ThumbResult.Jpeg(plain)
        } catch (_: CloudCryptoException) {
            // Changed on the phone, or not this key's: asked of the bucket again.
            forgetFile(file)
            null
        } catch (_: InterruptedIOException) {
            ThumbResult.Unavailable(OpenWhy.CLOSED)
        }
    }

    private suspend fun fetch(id: String, raw: ByteArray): ThumbResult {
        // A tile that scrolled away while it waited for a lane asks for nothing.
        coroutineContext.ensureActive()
        // The repository check once a session, inside the lane: a bucket that does not answer it holds at most a lane's worth of tiles.
        reader.checkRefusal()?.let { (why, refused) -> return ThumbResult.Unavailable(why, refused) }
        val sealed = try {
            reader.reads.get("t/$id", limit = MAX_SEALED.toInt())
        } catch (e: IOException) {
            if (e is S3Error && e.code == TOO_LARGE && !reader.closed) return ThumbResult.Damaged
            val (why, refused) = CloudReader.reasonOf(e, reader.closed)
            return ThumbResult.Unavailable(why, refused)
        }
        if (sealed == null) {
            none += id
            return ThumbResult.None
        }
        val plain = try {
            reader.openSmall(CloudFormat.KIND_THUMB, raw, sealed)
        } catch (_: CloudCryptoException) {
            return if (reader.closed) ThumbResult.Unavailable(OpenWhy.CLOSED) else ThumbResult.Damaged
        } catch (_: InterruptedIOException) {
            return ThumbResult.Unavailable(OpenWhy.CLOSED)
        }
        keep(id, sealed)
        return ThumbResult.Jpeg(plain)
    }

    /** Keeps [sealed] (as fetched) for [id] when there is room, then trims the folder to the cap. A copy that cannot be kept is no failure. */
    private fun keep(id: String, sealed: ByteArray) {
        if (freeBytes() < MIN_FREE_BYTES) return
        try {
            dir.mkdirs()
            val file = File(dir, id)
            val tmp = File(dir, "$id.${Thread.currentThread().id}.tmp")
            FileOutputStream(tmp).use { it.write(sealed) }
            val before = if (file.isFile) file.length() else 0L
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return
            }
            val at = now()
            file.setLastModified(at)
            noteDate(id, at)
            if (kept.addAndGet(sealed.size - before) > capBytes) trim()
        } catch (_: IOException) {
            // A full or failing cache only costs a request on the next visit.
        }
    }

    /**
     * Removes copies in [CachePolicy.thumbOrder] (the least recently used first, those of the last week last) until the folder is at [TRIM_TO_PERCENT]
     * of the cap, so the copies that come next do not trim again one by one. Each file's size and time are read once.
     */
    @Synchronized
    private fun trim() {
        val files = copies()
        val nowMs = now()
        val seen = files.map { CachePolicy.Kept(it.name, recent[it.name] ?: takenOf(it.name) ?: 0, it.lastModified(), it.length()) }
        var total = seen.sumOf { it.bytes }
        val bytes = seen.associate { it.id to it.bytes }
        for (id in CachePolicy.thumbsToEvict(seen, capBytes * TRIM_TO_PERCENT / 100, nowMs)) {
            if (File(dir, id).delete()) total -= bytes.getValue(id)
        }
        kept.set(total)
        // Dates of copies that went, or that are of the last week no more.
        val names = files.filter { it.exists() }.map { it.name }.toSet()
        if (recent.keys.removeIf { it !in names || !CachePolicy.isRecent(recent[it] ?: 0, nowMs) }) saveRecent()
    }

    /** A copy of [id] taken in the last week (when the list says so now) keeps its date beside it. */
    private fun noteDate(id: String, nowMs: Long) {
        val taken = takenOf(id) ?: return
        if (CachePolicy.isRecent(taken, nowMs) && recent.put(id, taken) != taken) saveRecent()
    }

    /** The kept copies (an id's own name; not the dates file, not a write a kill cut). */
    private fun copies(): List<File> = dir.listFiles()?.filter { it.isFile && isId(it.name) } ?: emptyList()

    private fun forgetFile(file: File) {
        val n = file.length()
        if (file.delete()) kept.addAndGet(-n)
        if (recent.remove(file.name) != null) saveRecent()
    }

    /** The kept copy of [id] goes (the item was deleted from the backup and its hold is over). */
    @Synchronized
    fun forget(id: String) {
        if (isId(id)) File(dir, id).takeIf { it.isFile }?.let(::forgetFile)
    }

    /** `recent`: one line per copy of the last week, its id and date taken. Written beside and renamed; a damaged one is no dates at all. */
    @Synchronized
    private fun saveRecent() {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$RECENT.tmp")
            tmp.writeText(recent.entries.joinToString("") { "${it.key} ${it.value}\n" }, Charsets.US_ASCII)
            if (!tmp.renameTo(File(dir, RECENT))) tmp.delete()
        } catch (_: IOException) {
            // Without it, a later process takes those copies for old ones: they may go sooner, never a wrong picture.
        }
    }

    private fun loadRecent() {
        val lines = try {
            File(dir, RECENT).takeIf { it.isFile && it.length() <= MAX_RECENT }?.readText(Charsets.US_ASCII)?.lines() ?: return
        } catch (_: IOException) {
            return
        }
        for (line in lines) {
            val p = line.split(' ')
            if (p.size == 2 && isId(p[0])) p[1].toLongOrNull()?.let { recent[p[0]] = it }
        }
    }

    /** At first use: the folders of other stamps go (another key or place), and what this one holds is counted. */
    @Synchronized
    private fun prepare() {
        if (kept.get() >= 0) return
        root.listFiles()?.filter { it.name != reader.stamp }?.forEach { it.deleteRecursively() }
        // A copy cut by a kill.
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".tmp") }?.forEach { it.delete() }
        loadRecent()
        val files = copies()
        kept.set(files.sumOf { it.length() })
        if (kept.get() > capBytes) trim()
        log.d(TAG, "prepare: ${files.size} kept")
    }

    /** "Clear saved copies": every kept thumbnail of every stamp. */
    @Synchronized
    fun clear() {
        root.deleteRecursively()
        none.clear()
        recent.clear()
        kept.set(-1)
    }

    companion object {
        /** The folder under the app's cache that holds the kept thumbnails. */
        const val DIR = "cloud-thumbs"
        /** About 8,000 thumbnails of about 30 KB. */
        const val CAP_BYTES = 256 * CachePolicy.MB

        /** A trim leaves this much of the cap. */
        const val TRIM_TO_PERCENT = 90

        /** A sealed thumbnail larger than this is not one of ours (about 320 px JPEGs are tens of kilobytes): damage, and the rest is not read. */
        const val MAX_SEALED = 256L * 1024
        const val MIN_FREE_BYTES = 1024L * 1024 * 1024
        const val LANES = 4
        const val METERED_LANES = 2
        private const val TOO_LARGE = "TooLarge"

        /** Beside the copies: the dates taken of those of the last week. */
        const val RECENT = "recent"
        private const val MAX_RECENT = 1L shl 20

        private fun isId(name: String) = name.length == 2 * CloudFormat.ID_BYTES && name.all { it in '0'..'9' || it in 'a'..'f' }
        private const val TAG = "ThumbStore"

        /** Stop using: every kept thumbnail goes. */
        fun forget(root: File) {
            root.deleteRecursively()
        }
    }
}
