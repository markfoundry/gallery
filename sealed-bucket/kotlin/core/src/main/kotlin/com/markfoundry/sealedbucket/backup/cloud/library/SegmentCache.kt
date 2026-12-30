package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The index segments of the bucket as this phone saved them (design sections 3.1 and 4): `no_backup/cloud-library/x/<name>` holds each segment's bytes
 * **exactly as the bucket sent them**, still sealed (never decrypted on disk, never re-encoded), so a later visit, an offline one included, reads the list
 * without asking for a segment again. A copy is kept only while the bucket still lists its name **with the same size** ([retain]); one that does not open
 * is kept too (it is the bucket's answer: asking again would not change it, and a changed object has another size).
 *
 * `list.json` beside the folder remembers what the last listing said, in the bucket's own order (so a merge reads the segments in the order the bucket lists
 * them, and an offline merge counts the ones it could not get), and when the list was last complete. It and the small `stamp` file hold the [stamp] of the
 * destination: a stamp that differs (another key or place) drops everything at first use, so one key's copies are never read with another's; a `list.json`
 * that cannot be read (damage) under the same stamp keeps the copies, and the next visit lists the bucket again and fetches only what is not saved. Nothing
 * here is a secret or a name of a photo. `h/<id>` holds the first 2,088 bytes (the header and the sealed metadata block) of each object that
 * no segment names yet ([head]), as the bucket sent them, so a later visit shows those files without asking again. Writes go beside under a name of their own (two caches of one process, the screen's and a restore's, share the
 * folder), are made durable, then renamed in place: a kill leaves the old file or the new one.
 */
@SealedBucketInternal
class SegmentCache(
    /** `no_backup/cloud-library`. */
    private val root: File,
    /** [CloudKeys.stamp][com.markfoundry.sealedbucket.backup.cloud.CloudKeys.stamp] of the destination (the reader's). */
    private val stamp: String,
    private val log: CoreLog = CoreLog.None,
    /** The phone's free space now (the volume of [root]; a folder that does not exist yet says 0, so this is the caller's to give). */
    private val freeBytes: () -> Long,
) {
    private val dir = File(root, DIR)
    private val heads = File(root, HEADS)
    private val manifestFile = File(root, MANIFEST)
    private val stampFile = File(root, STAMP)
    @Volatile private var prepared = false

    /**
     * What the last listing of `x/` said. [names]: the segments' names (32 lower-case hex) with their sizes, in the order the bucket listed them.
     * [cut]: the listing was not read to its end (it went round in circles, or named more than a list of ours can). [tooBig]: names whose body
     * came bigger than a segment can be although the listing gave that size (not fetched again while it lists them with it).
     */
    class Manifest(
        val names: List<Pair<String, Long>>,
        val strays: Int,
        val savedAtMs: Long,
        val cut: Boolean = false,
        val tooBig: Map<String, Long> = emptyMap(),
        /**
         * When the last look at the bucket's own objects found files that no segment names (0: none were found, or no look was made). A backup run
         * reads it: its check of the list against the bucket, which writes their entries, is due at once when this is later than its last one.
         */
        val unlistedAtMs: Long = 0,
    )

    /** Called by everything below: the first use drops what another stamp (or a damaged file) left, and sweeps what a kill cut short. */
    private fun prepare() {
        if (!prepared) prepareOnce()
    }

    @Synchronized
    private fun prepareOnce() {
        if (prepared) return
        val listed = readManifest()
        if ((listed?.first ?: readStamp()) != stamp) {
            root.deleteRecursively()
            // A failure to record the stamp is not fatal: the next use finds no stamp and starts empty again.
            writeStamp()
            writeManifest(Manifest(emptyList(), 0, 0))
        } else {
            // What a kill cut short; a write of another cache of this process may be going on right now, and is left alone.
            sweep(dir)
            sweep(heads)
            sweep(root)
            if (readStamp() != stamp) writeStamp()
            // A list file that cannot be read under this stamp: the copies stay (no list is shown until the next visit, which fetches only what is missing).
            if (listed == null) writeManifest(Manifest(emptyList(), 0, 0))
        }
        prepared = true
        log.d(TAG, "prepare: ${savedNames().size} saved")
    }

    /** The bytes saved for [name] exactly as fetched, or null when none are (or [name] is not a segment's name). */
    fun read(name: String): ByteArray? {
        if (!valid(name)) return null
        prepare()
        val file = File(dir, name)
        return try {
            if (file.isFile && file.length() <= MAX_SEGMENT) file.readBytes() else null
        } catch (_: IOException) {
            null
        }
    }

    /** Whether [name] is saved with exactly [size] bytes (what the bucket's listing says it has). */
    fun has(name: String, size: Long): Boolean {
        if (!valid(name)) return false
        prepare()
        val file = File(dir, name)
        return file.isFile && file.length() == size
    }

    /**
     * Saves [bytes] as [name] (written beside, made durable, renamed). False when it could not be kept: the phone is low on room (under [MIN_FREE_BYTES] free, or
     * [bytes] over [MAX_SEGMENT]) or a write failed. A copy that cannot be kept is no failure of a visit: the caller reads it from memory this time.
     */
    fun save(name: String, bytes: ByteArray): Boolean {
        if (!valid(name) || bytes.size > MAX_SEGMENT) return false
        prepare()
        if (freeBytes() < MIN_FREE_BYTES) return false
        return writeBeside(File(dir, name), bytes)
    }

    /** The names saved now (no particular order: the order of a merge is the manifest's). */
    fun saved(): Set<String> {
        prepare()
        return savedNames()
    }

    private fun savedNames(): Set<String> = dir.listFiles()?.filter { it.isFile && valid(it.name) }?.mapTo(HashSet()) { it.name } ?: emptySet()

    /** What the saved copies weigh together. */
    fun bytes(): Long {
        prepare()
        return dir.listFiles()?.filter { it.isFile && valid(it.name) }?.sumOf { it.length() } ?: 0L
    }

    /**
     * Keeps only what [listed] (the bucket's complete listing of `x/`: name to size) still names with the same size; every other saved copy is removed. **Call it
     * only with a complete listing**: a listing that failed part way must never wipe the saved copies.
     */
    fun retain(listed: Map<String, Long>) {
        prepare()
        dir.listFiles()?.forEach { f ->
            // A write of this process that is going on now is not this listing's to judge.
            if (f.name.endsWith(TMP)) {
                if (!ours(f)) f.delete()
            } else if (!valid(f.name) || listed[f.name] != f.length()) {
                f.delete()
            }
        }
    }

    /** Removes the saved copy of [name]. */
    fun drop(name: String) {
        if (!valid(name)) return
        prepare()
        File(dir, name).delete()
    }

    // ------------------------------------------------------------------------------------------------------------ heads of unlisted objects

    /** The head saved for the object [id] (64 lower-case hex), exactly as the bucket sent it, or null when none is. */
    fun head(id: String): ByteArray? {
        if (!validId(id)) return null
        prepare()
        val file = File(heads, id)
        return try {
            if (file.isFile && file.length() <= MAX_HEAD) file.readBytes() else null
        } catch (_: IOException) {
            null
        }
    }

    /** How many heads are kept, or -1 when not counted yet (or changed by something other than a save). */
    private var headCount = -1

    /** Saves [bytes] as the head of [id]. False when it was not kept (the phone is low on room, [MAX_HEADS] are kept already, or the write failed): it is then read again next time. */
    fun saveHead(id: String, bytes: ByteArray): Boolean {
        if (!validId(id) || bytes.size > MAX_HEAD) return false
        prepare()
        if (freeBytes() < MIN_FREE_BYTES) return false
        // Counted once, then kept: a look saves up to 2,000, and a folder of thousands is not listed for each.
        synchronized(this) {
            if (headCount < 0) headCount = heads.list()?.size ?: 0
            if (headCount >= MAX_HEADS) return false
            if (!writeBeside(File(heads, id), bytes)) return false
            headCount++
            return true
        }
    }

    /** Keeps only the heads of [ids] (the objects a whole listing still finds unnamed); a head of an object the list names now, or that is gone, is removed. */
    fun retainHeads(ids: Set<String>) {
        prepare()
        synchronized(this) { headCount = -1 }
        heads.listFiles()?.forEach { f ->
            if (f.name.endsWith(TMP)) {
                if (!ours(f)) f.delete()
            } else if (f.name !in ids) {
                f.delete()
            }
        }
    }

    /** Remembers when a look at the bucket's objects found files no segment names ([Manifest.unlistedAtMs]; 0: it found none), keeping the rest of what the last listing said. */
    fun noteUnlisted(atMs: Long): Boolean {
        prepare()
        val m = readManifest()?.second ?: return false
        return m.unlistedAtMs == atMs || writeManifest(Manifest(m.names, m.strays, m.savedAtMs, m.cut, m.tooBig, atMs))
    }

    /** What the last listing said, or null when there is none (nothing was listed yet on this phone, for this destination). */
    fun manifest(): Manifest? {
        prepare()
        return readManifest()?.second
    }

    /** Remembers [manifest] (false when it could not be written: the room is gone). */
    fun remember(manifest: Manifest): Boolean {
        prepare()
        return writeManifest(manifest)
    }

    /** "Clear saved copies": every saved segment and the listing go; the next visit reads the list again. */
    @Synchronized
    fun clear() {
        headCount = -1
        root.deleteRecursively()
        prepared = false
    }

    // ------------------------------------------------------------------------------------------------------------ the list.json file

    private fun readManifest(): Pair<String, Manifest>? = try {
        if (!manifestFile.isFile || manifestFile.length() > MAX_MANIFEST) {
            null
        } else {
            val o = JSONObject(manifestFile.readText())
            val names = o.getJSONArray("names").let { a ->
                (0 until a.length()).map { i -> a.getJSONArray(i).let { it.getString(0) to it.getLong(1) } }
            }
            val tooBig = o.optJSONArray("big")?.let { a -> (0 until a.length()).associate { i -> a.getJSONArray(i).let { it.getString(0) to it.getLong(1) } } }.orEmpty()
            if (names.any { !valid(it.first) } || tooBig.keys.any { !valid(it) }) null else o.getString("stamp") to Manifest(names, o.getInt("strays"), o.getLong("at"), o.optBoolean("cut"), tooBig, o.optLong("unlisted"))
        }
    } catch (_: JSONException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun writeManifest(m: Manifest): Boolean {
        val names = JSONArray()
        for ((n, s) in m.names) names.put(JSONArray().put(n).put(s))
        val o = JSONObject().put("v", 1).put("stamp", stamp).put("at", m.savedAtMs).put("strays", m.strays).put("names", names)
        if (m.cut) o.put("cut", true)
        if (m.unlistedAtMs != 0L) o.put("unlisted", m.unlistedAtMs)
        if (m.tooBig.isNotEmpty()) o.put("big", JSONArray().also { a -> for ((n, s) in m.tooBig) a.put(JSONArray().put(n).put(s)) })
        return writeBeside(manifestFile, o.toString().toByteArray())
    }

    private fun readStamp(): String? = try {
        if (stampFile.isFile && stampFile.length() <= MAX_STAMP) stampFile.readText() else null
    } catch (_: IOException) {
        null
    }

    private fun writeStamp(): Boolean = writeBeside(stampFile, stamp.toByteArray())

    /** [bytes] into [target]: written beside under a name of this write's own, made durable, renamed over it. False when it could not be. */
    private fun writeBeside(target: File, bytes: ByteArray): Boolean {
        val tmp = File(target.parentFile, "${target.name}.$PROCESS-${writes.incrementAndGet()}$TMP")
        return try {
            target.parentFile?.mkdirs()
            FileOutputStream(tmp).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (tmp.renameTo(target)) {
                true
            } else {
                tmp.delete()
                false
            }
        } catch (_: IOException) {
            tmp.delete()
            false
        }
    }

    /** What a kill of an earlier process left half written in [folder] (a write of this process is its own, and may be going on now). */
    private fun sweep(folder: File) {
        folder.listFiles()?.filter { it.isFile && it.name.endsWith(TMP) && !ours(it) }?.forEach { it.delete() }
    }

    companion object {
        /** The folder under the app's `no_backup` that holds the saved list. */
        const val ROOT = "cloud-library"
        private const val DIR = "x"
        private const val HEADS = "h"

        /** A head is the 24-byte header and the 2,064-byte sealed block; a file over this is not one. */
        private const val MAX_HEAD = 4096L

        /** Heads kept at most (about 42 MB, only while that many objects are in no part of the list): as many as the names one look keeps, so every look goes on from the last. */
        internal const val MAX_HEADS = 20_000
        private const val MANIFEST = "list.json"
        private const val STAMP = "stamp"
        private const val TMP = ".tmp"
        private const val TAG = "SegmentCache"

        /**
         * The biggest segment that is read or kept: 256 entries of the longest names and folders a phone has come to a few hundred kilobytes, so anything over this is
         * not a segment of ours (version 1 would have read up to 64 MB of it into memory; a phone does not).
         */
        const val MAX_SEGMENT = 4 * 1024 * 1024

        /** Nothing new is kept when the phone has less than this free (design section 3.7). */
        const val MIN_FREE_BYTES = 1024L * 1024 * 1024

        /** The list of a bucket of 100,000 items names about 400 segments: a list file over this is damage. */
        private const val MAX_MANIFEST = 4L * 1024 * 1024
        private const val MAX_STAMP = 256L

        /** This process's mark on the files it writes beside: a sweep removes only those of a process that is gone. */
        private val PROCESS = java.util.UUID.randomUUID().toString().replace("-", "").take(12)
        private val writes = java.util.concurrent.atomic.AtomicLong()

        private fun ours(f: File) = f.name.contains(".$PROCESS-")

        /** A segment's name is 32 lower-case hex characters, and nothing else is ever used as a file name here. */
        internal fun valid(name: String) = name.length == 32 && name.all { it in '0'..'9' || it in 'a'..'f' }

        private fun validId(id: String) = id.length == 64 && id.all { it in '0'..'9' || it in 'a'..'f' }

        /** Stop using: the saved list goes. */
        fun forget(root: File) {
            root.deleteRecursively()
        }
    }
}
