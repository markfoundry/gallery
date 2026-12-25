package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupRun
import com.markfoundry.gallery.domain.BackupSource
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** One file or folder at the destination. [modifiedMs] 0: the drive does not say. */
data class TargetEntry(val name: String, val sizeBytes: Long, val modifiedMs: Long, val isDir: Boolean)

/** The destination cannot be reached any more: unplugged, the grant was taken back, the provider is gone. The run stops. */
class TargetUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The destination is full. The run stops. */
class TargetFull(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Where a backup writes: a folder or drive the user picked ([SafBackupTarget]) or a plain folder (tests). Paths are
 * folder names under the destination's root, never separators. A target reports a lost destination as
 * [TargetUnavailable] and a full one as [TargetFull]; any other [IOException] means this one file failed.
 */
interface BackupTarget {
    /** What the ledger files its records under: the same for the same destination, every time. */
    val id: String

    /** The drive keeps the modified time a file is given, so a file there can be told from another by it. */
    val keepsModifiedTime: Boolean

    /** Bytes free at the destination; null when it does not say. */
    fun freeBytes(): Long?

    /** What is in [dir]; empty when the folder does not exist yet. */
    fun list(dir: List<String>): List<TargetEntry>

    /** Starts a new file called [tempName] in [dir] (making the folders). It is not a backup until [TargetFile.commit]. */
    fun startFile(dir: List<String>, tempName: String): TargetFile

    /** Removes one file of ours (a leftover partial one). The engine calls this only with names that end in the temp suffix. */
    fun delete(dir: List<String>, name: String): Boolean
}

/** A file being written. [commit] gives it its real name; until then it is a partial file nobody mistakes for a photo. */
interface TargetFile {
    val output: OutputStream

    /** Closes [output] and returns the size now at the destination. */
    fun finish(): Long

    /** Gives the finished file its name and, where the drive can hold it, its modified time. Throws if [name] is taken. */
    fun commit(name: String, modifiedMs: Long)

    /** Throws the partial file away. */
    fun discard()
}

/** Reads a file of this phone. Null when it cannot be read now. Backup only ever reads. */
fun interface SourceReader {
    fun open(source: BackupSource): InputStream?
}

/** What the ledger keeps between runs, per destination. SQLite on the phone, memory in tests. */
interface BackupLedger {
    fun records(target: String): Map<String, BackupRecord>

    fun record(target: String, record: BackupRecord)

    fun lastRun(target: String): BackupRun?

    fun setLastRun(target: String, run: BackupRun)

    /** Forgets everything about [target]. */
    fun clear(target: String)
}

/** The ledger key of a destination, the same wherever it is worked out. */
object BackupTargetIds {
    fun saf(tree: String): String = "saf:$tree"
}
