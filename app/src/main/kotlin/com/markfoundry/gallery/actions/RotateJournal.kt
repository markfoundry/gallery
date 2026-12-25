package com.markfoundry.gallery.actions

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * What an in-place rotate is about to write, kept on disk before the first byte goes into the photo, so that a rotate the
 * app was killed in the middle of (the HEIC thumbnail's `irot` byte written, the picture's not yet) can be put right at
 * the next Rotate of that photo instead of leaving a file whose parts turn differently, which every later turn would
 * refuse. The write itself undoes itself when it fails ([PatchWrite]); this is only for the process that dies.
 *
 * One small file per photo in [dir]: the photo's Uri, the length of the file that was checked, and each patch (offset,
 * old bytes, new bytes). Written to a temporary file, synced, then renamed, so a journal is either whole or not there.
 */
class RotateJournal(private val dir: File) {
    class Entry(val uri: String, val snapshotSize: Long, val patches: List<HeifRotate.Patch>)

    /** Keeps [entry] on disk (synced). Throws when that is not possible: the caller then writes nothing. */
    fun begin(entry: Entry) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("RotateJournal: no folder $dir")
        sweep()
        val target = fileFor(entry.uri)
        val temp = File(dir, target.name + ".tmp")
        try {
            FileOutputStream(temp).use { os ->
                DataOutputStream(os.buffered()).use { out ->
                    out.writeInt(MAGIC)
                    out.writeUTF(entry.uri)
                    out.writeLong(entry.snapshotSize)
                    out.writeInt(entry.patches.size)
                    for (p in entry.patches) {
                        out.writeLong(p.offset)
                        out.writeInt(p.old.size)
                        out.write(p.old)
                        out.write(p.bytes)
                    }
                    out.flush()
                    os.fd.sync()
                }
            }
            if (!temp.renameTo(target)) throw IOException("RotateJournal: could not rename $temp")
        } finally {
            temp.delete()
        }
    }

    /** Removes the journal of [uri] (the write is finished, or was put back). */
    fun end(uri: String) {
        fileFor(uri).delete()
    }

    /** The journal of [uri], or null when there is none or it cannot be read whole (a damaged one is removed). */
    fun pending(uri: String): Entry? {
        val file = fileFor(uri)
        if (!file.isFile) return null
        val entry = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                if (input.readInt() != MAGIC) return@use null
                val stored = input.readUTF()
                val size = input.readLong()
                val count = input.readInt()
                if (stored != uri || size < 0 || count !in 1..MAX_PATCHES) return@use null
                val patches = ArrayList<HeifRotate.Patch>()
                repeat(count) {
                    val offset = input.readLong()
                    val len = input.readInt()
                    if (offset < 0 || len !in 1..MAX_PATCH_BYTES) return@use null
                    val old = ByteArray(len).also { input.readFully(it) }
                    val bytes = ByteArray(len).also { input.readFully(it) }
                    patches += HeifRotate.Patch(offset, old, bytes)
                }
                if (input.read() != -1) return@use null
                Entry(stored, size, patches)
            }
        } catch (_: IOException) {
            null
        }
        if (entry == null) file.delete()
        return entry
    }

    /** Journals nobody came back for (the photo was deleted, say) go after a month. */
    private fun sweep(now: Long = System.currentTimeMillis()) {
        dir.listFiles()?.forEach { if (now - it.lastModified() > STALE_MS) it.delete() }
    }

    private fun fileFor(uri: String) = File(dir, Integer.toHexString(uri.hashCode()) + ".journal")

    /** What a journal says about the photo as it is now. */
    sealed interface Verdict {
        /** Every patched range holds its old bytes: the write never started or was put back. */
        data object Untouched : Verdict

        /** Every range holds its new bytes: the write finished (only the journal was left). Never undone. */
        data object Finished : Verdict

        /** Some ranges old, some new (or half way within one): [restore] puts them all back to the old bytes, in this order. */
        class Half(val restore: List<HeifRotate.Patch>) : Verdict

        /** A range holds bytes that are neither: someone else changed the file. Nothing is touched. */
        data object Foreign : Verdict
    }

    companion object {
        private const val MAGIC = 0x524A4E31
        private const val MAX_PATCHES = 64
        private const val MAX_PATCH_BYTES = 64
        private const val STALE_MS = 30L * 24 * 3600 * 1000

        /** [current] is what the photo holds at each of [entry]'s patch ranges (same order). */
        fun verdict(entry: Entry, current: List<ByteArray>): Verdict {
            if (current.size != entry.patches.size) return Verdict.Foreign
            var allOld = true
            var allNew = true
            val restore = ArrayList<HeifRotate.Patch>()
            for ((i, p) in entry.patches.withIndex()) {
                val cur = current[i]
                if (cur.size != p.old.size) return Verdict.Foreign
                val isOld = cur.contentEquals(p.old)
                val isNew = cur.contentEquals(p.bytes)
                if (!isOld && !isNew && !cur.indices.all { cur[it] == p.old[it] || cur[it] == p.bytes[it] }) return Verdict.Foreign
                if (!isOld) allOld = false
                if (!isNew) allNew = false
                if (!isOld) restore += HeifRotate.Patch(p.offset, cur, p.old)
            }
            return when {
                allOld -> Verdict.Untouched
                allNew -> Verdict.Finished
                else -> Verdict.Half(restore.asReversed())
            }
        }
    }
}
