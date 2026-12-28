package com.markfoundry.gallery.backup.cloud.library

import com.markfoundry.gallery.log.Log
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
 * them, and an offline merge counts the ones it could not get), and when the list was last complete. It holds the [stamp] of the destination: a stamp that
 * differs (another key or place) drops everything at first use, so one key's copies are never read with another's. Nothing here is a secret or a name of a photo.
 * Writes go beside, are made durable, then renamed in place: a kill leaves the old file or the new one.
 */
class SegmentCache(
    /** `no_backup/cloud-library`. */
    private val root: File,
    /** [CloudKeys.stamp][com.markfoundry.gallery.backup.cloud.CloudKeys.stamp] of the destination (the reader's). */
    private val stamp: String,
    /** The phone's free space now (the volume of [root]; a folder that does not exist yet says 0, so this is the caller's to give). */
    private val freeBytes: () -> Long,
) {
    private val dir = File(root, DIR)
    private val manifestFile = File(root, MANIFEST)
    @Volatile private var prepared = false

    /** What the last listing of `x/` said. [names]: the segments' names (32 lower-case hex) with their sizes, in the order the bucket listed them. */
    class Manifest(val names: List<Pair<String, Long>>, val strays: Int, val savedAtMs: Long)

    /** Called by everything below: the first use drops what another stamp (or a damaged file) left, and sweeps what a kill cut short. */
    private fun prepare() {
        if (!prepared) prepareOnce()
    }

    @Synchronized
    private fun prepareOnce() {
        if (prepared) return
        val current = readManifest()
        if (current == null || current.first != stamp) {
            root.deleteRecursively()
            // A failure to record the stamp is not fatal: the next use finds no stamp and starts empty again.
            writeManifest(Manifest(emptyList(), 0, 0))
        } else {
            dir.listFiles()?.filter { it.name.endsWith(TMP) }?.forEach { it.delete() }
        }
        prepared = true
        Log.d(TAG, "prepare: ${savedNames().size} saved")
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
        val tmp = File(dir, "$name.${Thread.currentThread().id}$TMP")
        return try {
            dir.mkdirs()
            FileOutputStream(tmp).use {
                it.write(bytes)
                it.fd.sync()
            }
            if (tmp.renameTo(File(dir, name))) {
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
            if (f.name.endsWith(TMP) || !valid(f.name) || listed[f.name] != f.length()) f.delete()
        }
    }

    /** Removes the saved copy of [name]. */
    fun drop(name: String) {
        if (!valid(name)) return
        prepare()
        File(dir, name).delete()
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
            if (names.any { !valid(it.first) }) null else o.getString("stamp") to Manifest(names, o.getInt("strays"), o.getLong("at"))
        }
    } catch (_: JSONException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun writeManifest(m: Manifest): Boolean {
        val tmp = File(root, "$MANIFEST$TMP")
        return try {
            root.mkdirs()
            val names = JSONArray()
            for ((n, s) in m.names) names.put(JSONArray().put(n).put(s))
            FileOutputStream(tmp).use {
                it.write(JSONObject().put("v", 1).put("stamp", stamp).put("at", m.savedAtMs).put("strays", m.strays).put("names", names).toString().toByteArray())
                it.fd.sync()
            }
            if (tmp.renameTo(manifestFile)) {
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

    companion object {
        /** The folder under the app's `no_backup` that holds the saved list. */
        const val ROOT = "cloud-library"
        private const val DIR = "x"
        private const val MANIFEST = "list.json"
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

        /** A segment's name is 32 lower-case hex characters, and nothing else is ever used as a file name here. */
        internal fun valid(name: String) = name.length == 32 && name.all { it in '0'..'9' || it in 'a'..'f' }

        /** Stop using: the saved list goes. */
        fun forget(root: File) {
            root.deleteRecursively()
        }
    }
}
