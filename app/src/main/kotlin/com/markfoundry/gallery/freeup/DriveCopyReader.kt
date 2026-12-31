package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.sealedbucket.backup.BackupTarget
import com.markfoundry.sealedbucket.backup.TargetEntry
import com.markfoundry.sealedbucket.backup.TargetFull
import com.markfoundry.sealedbucket.backup.TargetUnavailable
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The drive's copies read back for a check (design 1.4), over the backup's own [BackupTarget] (a [com.markfoundry.gallery.backup.SafBackupTarget]
 * made for this session, so no folder id of an older run is used). Strict where the backup is lenient on purpose
 * ([com.markfoundry.sealedbucket.backup.DrivePresence] believes a failed listing and a missing size): a listing that fails is "not checked",
 * a missing name or a folder in its place is "missing", a listed size that differs is "different", and a size the drive does not
 * give is decided by the full read. The file is opened through the entry of the listing just made, never by a stored handle.
 *
 * [reachable] is the grant and the drive answering; [dropCache] is told each stream before it is read (a hook for tests: the phone
 * passes none, as Android has no public call that drops a file's cached pages; see [DriveCopies]).
 */
class DriveCopyReader(
    private val target: BackupTarget,
    override val destination: FreeUpDestination,
    private val reachable: () -> Boolean,
    private val dropCache: (InputStream) -> Unit = {},
) : CopyReader {
    override fun prepare() {
        if (!reachable()) throw TargetUnavailable("the drive is not there")
    }

    /** The folder parts and the name of [destPath]; null for a path that cannot be a copy of ours. */
    private fun split(destPath: String): Pair<List<String>, String>? {
        val parts = destPath.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return parts.dropLast(1) to parts.last()
    }

    /** A fresh listing of [dir]; null when it failed for a reason of its own. A drive that is gone is thrown. */
    private fun listing(dir: List<String>): List<TargetEntry>? = try {
        target.list(dir)
    } catch (e: TargetUnavailable) {
        throw e
    } catch (e: TargetFull) {
        null
    } catch (e: IOException) {
        if (!reachable()) throw TargetUnavailable("the drive went away", e)
        null
    } catch (e: RuntimeException) {
        if (!reachable()) throw TargetUnavailable("the drive went away", e)
        null
    }

    /** The entry called [name]: exactly, else the one entry whose name differs only in case (FAT and exFAT keep no case apart). */
    private fun find(entries: List<TargetEntry>, name: String): TargetEntry? =
        entries.firstOrNull { it.name == name } ?: entries.filter { it.name.equals(name, ignoreCase = true) }.singleOrNull()

    override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead {
        val (dir, name) = split(destPath) ?: return CopyRead.Missing
        val entries = listing(dir) ?: return CopyRead.NotChecked
        val entry = find(entries, name) ?: return CopyRead.Missing
        if (entry.isDir) return CopyRead.Missing
        if (entry.sizeBytes >= 0 && entry.sizeBytes != expectedSize) return CopyRead.OtherSize(entry.sizeBytes)
        val input = try {
            target.open(dir, entry)
        } catch (e: TargetUnavailable) {
            throw e
        } catch (e: IOException) {
            if (!reachable()) throw TargetUnavailable("the drive went away", e)
            null
        } catch (e: RuntimeException) {
            if (!reachable()) throw TargetUnavailable("the drive went away", e)
            null
        } ?: return CopyRead.NotChecked
        return try {
            input.use { stream ->
                runCatching { dropCache(stream) }
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(CHUNK)
                var size = 0L
                while (true) {
                    if (stop()) return CopyRead.Stopped
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                    size += n
                }
                // A drive's copy is always read whole.
                CopyRead.Read(Fingerprint(size, digest.digest().joinToString("") { "%02x".format(it) }), entry.name, level = ReadLevel.WHOLE)
            }
        } catch (e: TargetUnavailable) {
            throw e
        } catch (e: IOException) {
            // A read that failed half way: a drive pulled mid-read ends the check, anything else is this copy not checked.
            if (!reachable()) throw TargetUnavailable("the drive went away", e)
            CopyRead.NotChecked
        }
    }

    override fun look(copies: Map<String, Long>): Map<String, CopyLook> {
        val out = HashMap<String, CopyLook>()
        val listings = HashMap<List<String>, List<TargetEntry>?>()
        for ((path, size) in copies) {
            val (dir, name) = split(path) ?: run {
                out[path] = CopyLook.MISSING
                null
            } ?: continue
            val entries = listings.getOrPut(dir) { listing(dir) }
            out[path] = when {
                entries == null -> CopyLook.NOT_CHECKED
                else -> {
                    val e = find(entries, name)
                    when {
                        e == null || e.isDir -> CopyLook.MISSING
                        e.sizeBytes < 0 -> CopyLook.NOT_CHECKED
                        e.sizeBytes != size -> CopyLook.OTHER_SIZE
                        else -> CopyLook.THERE
                    }
                }
            }
        }
        return out
    }

    private companion object {
        const val CHUNK = 256 * 1024
    }
}
