package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * The SHA-256 of a phone's file, read to find a copy already at the destination (spec/DEDUP.md sections 3 and 4): of the bytes the upload would
 * send (with photo-location access the file's own, without it the view with the location blanked), streamed through the caller's buffer and cut
 * short by [hash]'s stop at the next read. A hash is trusted only for the file as the plan has it: the bytes read are exactly the plan's size, and
 * after the read the library gives the plan's size and time, with the generation it gave before the read. Kept for this run only (a file that waits for its twin
 * is not read again), and used again only while the library still gives that size, time and generation; never kept between runs. Each upload hashes
 * on its own thread.
 */
internal class ContentHasher(private val reader: SourceReader) {
    private class Read(val sha256: String, val generation: Long)

    private val known = ConcurrentHashMap<String, Read>()

    sealed interface Result {
        /** [sha256] is of the file as the plan has it, now. */
        class Known(val sha256: String) : Result

        /** Not hashed: the library cannot say, the read failed, or the file is not the plan's any more. */
        data object Unknown : Result

        /** Stopped while it was read: the file is closed and nothing of it is kept. */
        data object Stopped : Result
    }

    fun hash(s: BackupSource, buffer: ByteArray, stop: () -> Boolean): Result {
        val before = reader.stat(s) ?: return Result.Unknown
        known[s.key]?.takeIf { it.generation == before.generation }?.let { return Result.Known(it.sha256) }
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
        // Written over while it was read, even with the same size and time: the generation moved on.
        if (total != s.sizeBytes || asPlanned(s)?.generation != before.generation) return Result.Unknown
        val sha = CloudKeys.hex(digest.digest())
        known[s.key] = Read(sha, before.generation)
        return Result.Known(sha)
    }

    /** What the library says of [s]'s file now, when that is the plan's size and modified time. */
    private fun asPlanned(s: BackupSource): FileStat? = reader.stat(s)?.takeIf { it.sizeBytes == s.sizeBytes && it.modifiedMs == s.modifiedMs }

    companion object {
        /** The read buffer of one upload's hashing. */
        const val BUFFER = 1024 * 1024
    }
}
