package com.markfoundry.gallery.backup

import com.markfoundry.gallery.domain.BackupRecord
import com.markfoundry.gallery.domain.BackupRun
import com.markfoundry.gallery.domain.BackupSkip
import com.markfoundry.gallery.domain.BackupSource
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One file or folder at the destination. [modifiedMs] 0: the drive does not say. [ref] is the target's own handle for it
 * (a document id) when the listing gave one, so a listed file is opened without looking its name up in the folder again.
 */
data class TargetEntry(val name: String, val sizeBytes: Long, val modifiedMs: Long, val isDir: Boolean, val ref: String? = null)

/** The destination cannot be reached any more: unplugged, the grant was taken back, the provider is gone. The run stops. */
class TargetUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

/** A stop (or a hold) was asked while a finished file was being given its name by a second copy; nothing of it is left. */
class CommitInterrupted : IOException("stopped while the copy was being finished")

/** The destination is full. The run stops. */
class TargetFull(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The destination takes no writes at all (a write-protected card). The run stops; unplugging is not the cause. */
class TargetReadOnly(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The drive refuses this file for what it is, however often it is tried: a file over 4 GiB on FAT32. It is not tried
 * again until the file changes, and the other files go on.
 */
class TargetFileTooBig(message: String, cause: Throwable? = null) : IOException(message, cause)

/** The ledger could not be written: this phone has no room left. The run stops; nothing is lost. */
class LedgerFull(cause: Throwable? = null) : RuntimeException("the phone has no room for the backup's list", cause)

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

    /**
     * Asked before a run that has files to write, once: throws [TargetReadOnly] when the destination takes no writes at all
     * (a write-protected card), [TargetUnavailable] when it is not there. The default asks nothing.
     */
    fun preflight() {}

    /** Bytes free at the destination; null when it does not say. */
    fun freeBytes(): Long?

    /** What is in [dir]; empty when the folder does not exist yet. */
    fun list(dir: List<String>): List<TargetEntry>

    /**
     * A file already at the destination, to read; null when it is not there (or cannot be read). Never changes anything.
     * An [entry] that [list] returned is opened by its handle: looking a name up lists the folder, which for every file of
     * a folder of thousands (a lost ledger) would be thousands of listings.
     */
    fun open(dir: List<String>, entry: TargetEntry): InputStream?

    /** Starts a new file called [tempName] in [dir] (making the folders). It is not a backup until [TargetFile.commit]. */
    fun startFile(dir: List<String>, tempName: String): TargetFile

    /** Removes one file of ours (a leftover partial one). The engine calls this only with names that end in the temp suffix. */
    fun delete(dir: List<String>, name: String): Boolean
}

/** A file being written. [commit] gives it its real name; until then it is a partial file nobody mistakes for a photo. */
interface TargetFile {
    val output: OutputStream

    /** Closes [output], makes sure the bytes reached the drive (a failure to sync throws), and returns the size now at the destination. */
    fun finish(): Long

    /** The finished file, read back from the drive to check it (after [finish], before [commit]); null when the drive cannot. */
    fun readBack(): InputStream?

    /**
     * From now on [stop] is asked while [commit] works at length (a drive that cannot rename gets a second copy of the
     * whole file); when it says true [commit] throws [CommitInterrupted] and leaves no second copy. Most targets rename and ask nothing.
     */
    fun interruptWhen(stop: () -> Boolean) {}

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

    /** Files the drive refused for what they are, until they change. */
    fun skipped(target: String): Map<String, BackupSkip>

    fun skip(target: String, skip: BackupSkip)

    /** How the last run ended; null when none did yet. */
    fun lastFinish(target: String): BackupFinish?

    fun setFinish(target: String, finish: BackupFinish)

    /**
     * Marks the ending written at [atMs] as shown, in one step with reading it: another run may have ended meanwhile, and
     * its ending is not shown yet, so it is left as it is ([shownIfWrittenAt]).
     */
    fun markFinishShown(target: String, atMs: Long)

    /** Whether the phone has room to write to the ledger at all; a run does not start without it. */
    fun hasRoom(): Boolean = true

    /** Forgets everything about [target]. */
    fun clear(target: String)

    /**
     * Forgets the one row of [key] at [target] ("Back up again" of Free up space: a copy that does not match the photo), so the next
     * run copies the file again beside the old copy, never over it. No default on purpose: a ledger that kept the row would keep a bad
     * copy trusted.
     */
    fun forget(target: String, key: String)
}

/** The ledger key of a destination, the same wherever it is worked out. */
object BackupTargetIds {
    fun saf(tree: String): String = "saf:$tree"
}
