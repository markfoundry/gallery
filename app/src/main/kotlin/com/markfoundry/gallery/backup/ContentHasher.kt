package com.markfoundry.gallery.backup

import com.markfoundry.gallery.backup.cloud.CloudKeys
import com.markfoundry.gallery.domain.BackupHash
import com.markfoundry.gallery.domain.BackupSource
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The SHA-256 of a phone's file, read to find a copy already at the destination (docs/DEDUP.md sections 3 and 4). Only when the reader gives the
 * file's own bytes (never a view with its location blanked), streamed through the caller's buffer and cut short by [hash]'s stop at the next read.
 * A hash is trusted only for the size and modified time the plan gives the file: the bytes read must be that many, and the library must still give
 * the file that size and time once they are read. A hash kept from before (the ledger's, or this run's) is used only for that same size and time, and
 * only while the library still gives them; any other file is not hashed and goes as before. Each upload hashes on its own thread.
 */
internal class ContentHasher(private val reader: SourceReader, kept: Map<String, BackupHash>) {
    private val known = ConcurrentHashMap(kept)

    sealed interface Result {
        /** [hash] is of the file as the plan has it; [fresh]: it was read now, and is for the ledger to keep. */
        class Known(val hash: BackupHash, val fresh: Boolean) : Result

        /** Not hashed: the reader gives no originals, the library cannot say, the read failed, or the file is not the plan's any more. */
        data object Unknown : Result

        /** Stopped while it was read: the file is closed and nothing of it is kept. */
        data object Stopped : Result
    }

    fun hash(s: BackupSource, buffer: ByteArray, stop: () -> Boolean): Result {
        if (!reader.readsOriginals) return Result.Unknown
        known[s.key]?.takeIf { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs }?.let {
            return if (unchanged(s)) Result.Known(it, fresh = false) else Result.Unknown
        }
        val input = try {
            reader.open(s)
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } ?: return Result.Unknown
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            input.use {
                while (true) {
                    if (stop()) return Result.Stopped
                    val n = it.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    total += n
                }
            }
        } catch (e: IOException) {
            return Result.Unknown
        }
        if (total != s.sizeBytes || !unchanged(s)) return Result.Unknown
        val hash = BackupHash(s.key, s.sizeBytes, s.modifiedMs, CloudKeys.hex(digest.digest()))
        known[s.key] = hash
        return Result.Known(hash, fresh = true)
    }

    /** The library still gives [s]'s file the size and modified time of the plan. */
    private fun unchanged(s: BackupSource): Boolean = reader.stat(s)?.let { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs } == true

    companion object {
        /** The read buffer of one upload's hashing. */
        const val BUFFER = 1024 * 1024
    }
}
