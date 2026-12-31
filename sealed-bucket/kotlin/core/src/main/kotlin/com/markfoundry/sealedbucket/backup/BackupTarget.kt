package com.markfoundry.sealedbucket.backup

import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupRemoved
import com.markfoundry.sealedbucket.domain.BackupRun
import com.markfoundry.sealedbucket.domain.BackupSkip
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * One file or folder at the destination. [modifiedMs] 0: the drive does not say. [ref] is the target's own handle for it
 * (a document id) when the listing gave one, so a listed file is opened without looking its name up in the folder again.
 */
data class TargetEntry(val name: String, val sizeBytes: Long, val modifiedMs: Long, val isDir: Boolean, val ref: String? = null)

/** The destination cannot be reached any more: unplugged, the grant was taken back, the provider is gone. The run stops. */
open class TargetUnavailable(message: String, cause: Throwable? = null) : IOException(message, cause)

/** A stop (or a hold) was asked while a finished file was being given its name by a second copy; nothing of it is left. */
class CommitInterrupted : IOException("stopped while the copy was being finished")

/** The destination is full. The run stops. */
open class TargetFull(message: String, cause: Throwable? = null) : IOException(message, cause)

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

/**
 * What one upload stored, for the ledger row ([KeyedTarget.storedAs]): [sha256], the SHA-256 (lower-case hex) of the plain bytes as they
 * went into the seal (hashed from the stream that was sealed, never from a second read of the file), and [tag], the destination's tag of
 * the stored object, made only when that tag is the checksum of the very bytes sent (a bucket: its `ETag` after the write, equal to the
 * MD5 form of the sealed bytes). A destination whose tag is of another form makes none.
 */
data class StoredCopy(val sha256: String, val tag: String)

/** A file being written. [commit] gives it its real name; until then it is a partial file nobody mistakes for a photo. */
interface TargetFile {
    val output: OutputStream

    /** Closes [output], makes sure the bytes reached the drive (a failure to sync throws), and returns the size now at the destination. */
    fun finish(): Long

    /** The finished file, read back from the drive to check it (after [finish], before [commit]); null when the drive cannot. */
    fun readBack(): InputStream?

    /**
     * The target checks the file itself and does not want it read back (a bucket: the server checks every part against the signed
     * hash, the upload is completed atomically and its length is asked for afterwards; reading a cloud copy back would double the
     * traffic). The engine then skips [readBack]. A drive says false.
     */
    val checkedByTarget: Boolean get() = false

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

/**
 * A target that names each file by what it is, not by a folder and a name: a bucket files a photo under an id worked out from
 * the file's key, size and modified time ([com.markfoundry.sealedbucket.backup.cloud.BucketBackupTarget]). The engine then does not
 * list folders or claim names for it: it asks [alreadyHas] (a lookup by id) for a file the ledger has no row for, hands the
 * source to [startFile] and records [pathFor] in the ledger, and it may upload [uploadsAtOnce] files at once ([KeyedUploads]): [alreadyHas],
 * [startFile] and the [TargetFile]s it makes are then called from several threads, one file each. Everything else of a run is the same as for a drive.
 */
interface KeyedTarget : BackupTarget {
    /** Starts the upload of [source]; the target works out the id. Throws [TargetFileTooBig] for a file its parts cannot hold. */
    fun startFile(source: BackupSource): TargetFile

    /** [source] is at the destination already (found by its id, not by listing), so it need not be written again. */
    fun alreadyHas(source: BackupSource): Boolean

    /** What the ledger keeps as the place of [source] (never shown). */
    fun pathFor(source: BackupSource): String

    /**
     * What this run's own upload of [source] stored, asked once after its [TargetFile.commit] for the ledger row: null when this run did
     * not upload it (found there, a duplicate) or when the destination did not vouch for the bytes ([StoredCopy]). Given once, then forgotten.
     */
    fun storedAs(source: BackupSource): StoredCopy? = null

    /**
     * Asked at the start of a run, before the plan is made, with the number of rows the ledger holds for this destination: the target
     * may check its own records of the destination against what is really there (a bucket looks at its index every few days) and so
     * learn which ledger rows are no longer true ([isThere]). Throws [TargetUnavailable] and [TargetFull] like any other call.
     */
    fun prepare(ledgerRows: Int) {}

    /**
     * Asked after [BackupTarget.preflight]: the destination found out then that what [prepare] believed is stale (a bucket whose key object was gone
     * had been wiped or replaced, so the ledger's rows may be untrue). The engine then calls [prepare] again and plans again, in the same run.
     */
    fun needsReplan(): Boolean = false

    /** A ledger row is still true: the file is at the destination. A drive is asked by listing its folders ([DrivePresence]); a bucket by what [prepare] found. */
    fun isThere(record: BackupRecord): Boolean = true

    /** Told once the plan is made: [pending] files to write, and how many rows the ledger holds for this destination (none: a first run or a lost ledger). */
    fun planned(pending: Int, ledgerRows: Int) {}

    /**
     * Files the destination's own records say it holds and that it does not, as found by [prepare] and not put right by this run.
     * Not zero is a loss: the run's ending says so ([BackupResult.lost]).
     */
    fun lostCount(): Int = 0

    /** Records of the destination that cannot be read, or are missing by their numbers ([BackupResult.damaged]); the files they listed are not necessarily gone. */
    fun damagedCount(): Int = 0

    /** The end of a run, however it ended: the target puts down what it holds (the index). Must not throw. */
    fun finishRun() {}

    /**
     * These places are to be backed up again though their ids were deleted ("Back up again": the ledger's removed row is marked): the destination sends
     * each as a new copy whatever it holds of the id, and writes its entry later than the deletion.
     */
    fun backUpAgain(places: Set<String>) {}

    /**
     * Places whose id was deleted from the backup **while this run went on** (found when the list was looked at again before a segment was stored),
     * with the tombstone's time: asked after [finishRun], so the ledger's row of a file this run sent and another device deleted is settled at once.
     */
    fun deletedMeanwhile(): Map<String, Long> = emptyMap()

    /**
     * Asked after [finishRun]: whether every file this destination was sent is in the list a restore reads. A bucket whose index entries are still only in
     * this device's journal looks at the bucket and tries once more to store them, and answers false while any is left: such a file is in the bucket and
     * no other device can find it. A target with no list of its own answers true. Must not throw.
     */
    fun listed(): Boolean = true

    /**
     * A run ended as [result]: the destination counts how many runs in a row have ended without reaching it ([BackupEndings.unreachableAfter]),
     * keeps the count for the next run, and answers it (this run included, and zero once the series of retries is over: [BackupEndings.unreachableToKeep]). A target that keeps no such count answers zero.
     */
    fun noteEnd(result: BackupResult): Int = 0

    /** The worker is done with this target for good: it zeroes the keys it holds. The target is not used again. Must not throw. */
    fun release() {}

    /** Files the engine may upload at once ([KeyedUploads]); 1: one at a time. Never more than [UploadSlots.MAX]. */
    val uploadsAtOnce: Int get() = 1

    /** What one upload of [source] holds in memory while it runs (a bucket: its part buffer). */
    fun uploadMemory(source: BackupSource): Long = 0

    /** What the uploads in flight may hold together: a file that would pass it waits ([UploadSlots]). */
    val uploadMemoryBudget: Long get() = Long.MAX_VALUE

    /**
     * Asked once a run, after the preflight and before the first upload (spec/DEDUP.md): the destination reads what it holds by content. False when it
     * cannot now or is not to ("Skip files already backed up" off): no file is hashed, and every file is uploaded as before. Must not throw.
     */
    fun readContents(): Boolean = false

    /**
     * The ledger path of an object of the destination that holds exactly [source]'s bytes, whose SHA-256 is [sha256], and that is seen whole now (the
     * length a listing or a `HEAD` gives is the one those bytes make), or null: then [source] is uploaded. Asked from the uploads' threads. Throws as
     * [alreadyHas] does.
     */
    fun holderOf(source: BackupSource, sha256: String): String? = null

    /**
     * Asked once in a run that has files to write, after [BackupTarget.preflight] and before the first upload (spec/CLOUD_DELETE.md sections 3.6 and
     * 5.3): what the destination's list says was deleted from the backup. [asked] are the places of the ledger's removed rows, for which it also says
     * whether the item is live again. Null: a destination nothing is ever deleted from (a drive). A list that cannot be fetched throws
     * [TargetUnavailable]: the run then uploads nothing, because a file deleted on another device would be sent again.
     */
    fun deletions(asked: Set<String>): Deletions? = null

    /**
     * The engine ended the run while uploads were in flight (the pacer, the Vault hold, a run-ending answer to another upload): with [on] true every
     * request in flight ends as a Stop would; false once every upload has ended, so the end of the run ([finishRun]) still reaches the destination.
     */
    fun halt(on: Boolean) {}
}

/**
 * What a destination's list says of deleted items, by the place a ledger row names (`o/<id>`): [removedAt] holds every place deleted from the
 * backup with the time of the tombstone that decides it; [liveAt] the places asked about that are live, with the time of the entry shown.
 */
class Deletions(
    val removedAt: Map<String, Long>,
    val liveAt: Map<String, Long> = emptyMap(),
    /** The bytes the destination fetched to say this (0 when it read nothing new): a run on a counted link is told ([BackupControl.listRead]). */
    val fetchedBytes: Long = 0,
)

/** Reads a file of this phone. Null when it cannot be read now. Backup only ever reads. */
fun interface SourceReader {
    fun open(source: BackupSource): InputStream?

    /** What the library says of [source]'s file now, or null when it cannot say: a file is hashed only when it can. */
    fun stat(source: BackupSource): FileStat? = null
}

/**
 * What the library says of a file now: its size, its modified time (in milliseconds, as [BackupSource.modifiedMs]) and MediaStore's
 * `GENERATION_MODIFIED`, which moves on once MediaStore sees a write, so a file written over with the same size and time is told apart.
 */
data class FileStat(val sizeBytes: Long, val modifiedMs: Long, val generation: Long)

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

    /**
     * The files whose copy was deleted from the backup on purpose, by key (spec/CLOUD_DELETE.md section 5.4). They are never among
     * [records]. The four members below have no default on purpose: a ledger that passed them by would let a deleted file count as
     * backed up, or be uploaded again.
     */
    fun removed(target: String): Map<String, BackupRemoved>

    /**
     * Every row of [records] whose place is [dest] leaves the copied files and becomes a [removed] row with the tombstone's time [atMs],
     * in one step (all of them or none): the file itself and every file recorded as held by its object. Returns how many moved.
     */
    fun markRemoved(target: String, dest: String, atMs: Long): Int

    /** A file with no row of its own whose object was deleted from the backup: it is kept as removed, so no run uploads it. */
    fun recordRemoved(target: String, removed: BackupRemoved)

    /**
     * The [removed] rows whose place is [dest] are copied files again (the item was put back on another device), in one step. A key
     * that has a copied row by now (the file was changed and backed up as a new one) keeps that row. Returns how many rows left [removed].
     */
    fun unremove(target: String, dest: String): Int
}

/** The ledger key of a destination, the same wherever it is worked out. */
object BackupTargetIds {
    fun saf(tree: String): String = "saf:$tree"

    /** A bucket destination: its host, bucket and folder prefix (never a key). The same for the same destination, on every run. */
    fun cloud(host: String, bucket: String, prefix: String): String = "cloud:$host/$bucket/$prefix"
}

/**
 * Everything the ledger says of one destination's files, **read together**: what was copied, what the destination refused, and what was deleted from the
 * backup on purpose. A count of the files that wait made without the last ([BackupPlanner.plan] with two maps) shows a deleted file as waiting for ever, so a
 * host makes its plans through this and never from part of it.
 */
class LedgerFacts(val records: Map<String, BackupRecord>, val skipped: Map<String, BackupSkip>, val removed: Map<String, BackupRemoved>) {
    fun plan(sources: List<BackupSource>, isOnDrive: (BackupRecord) -> Boolean = { true }): com.markfoundry.sealedbucket.domain.BackupPlan = com.markfoundry.sealedbucket.domain.BackupPlanner.plan(sources, records, skipped, isOnDrive, removed)

    companion object {
        fun of(ledger: BackupLedger, target: String): LedgerFacts = LedgerFacts(ledger.records(target), ledger.skipped(target), ledger.removed(target))
    }
}
