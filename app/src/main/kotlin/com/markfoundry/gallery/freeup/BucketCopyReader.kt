package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.sealedbucket.backup.TargetUnavailable

/** What a bucket session found for one object ([BucketSession.verify]). Only [Whole] can make an item verified. */
sealed interface BucketRead {
    /**
     * A live entry with this size and hash, not rebuilt, in an index read whole now, and the object read back now: whole, or
     * spot-checked ([level], no default, with the [parts] read); [tag]: its `ETag`, "" for none.
     */
    data class Whole(val print: Fingerprint, val tag: String = "", val level: ReadLevel, val parts: List<CopyPart> = emptyList()) : BucketRead

    /** No live entry names the object, it is not in the bucket, or the last backup check found it missing. */
    data object Missing : BucketRead

    /** The entry says another size. */
    data class OtherSize(val size: Long) : BucketRead

    /** The object's head is another file's: another length, a block that does not open under this key, or of another id. */
    data object NotSame : BucketRead

    /** The entry has no checksum (found again after a lost ledger). */
    data object NoHash : BucketRead

    /** Not known: the network, an answer that cannot be used. */
    data object NotChecked : BucketRead
}

/**
 * One read-only session of the bucket for a check or a move (sealed-bucket/spec/CLOUD_DELETE.md section 11), made by [BucketCopies] over the package's
 * `CopyCheck`: the marker, the key object and the whole index were read when it was made. It never writes to the bucket.
 */
interface BucketSession {
    /** The copy at [objectPath] (`o/<id>`) of a file of [size] bytes (guards 3, 5 and 6 of section 12.1); [stop] cuts its read-back short. */
    fun verify(objectPath: String, size: Long, stop: () -> Boolean = { false }): BucketRead

    /**
     * The look before a move: the new segments read, then a `HEAD` of each object with the exact length its size makes and, for a path in
     * [tags], the `ETag` its read-back gave (another one: [CopyLook.OTHER_SIZE]; a provider that gives none: the length alone).
     */
    fun look(expected: Map<String, Fingerprint>, tags: Map<String, String> = emptyMap()): Map<String, CopyLook>

    /**
     * [look] for the Quick check, which takes its answer in place of a read-back: an object counts only with its upload's tag given in
     * [tags], of a checksum's form and not weak, the same on the `HEAD`, and in the cloud's standard storage class (an archived object
     * keeps its length and tag, and cannot be read). Anything else is [CopyLook.NOT_CHECKED].
     */
    fun lookStrict(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook>

    /** The look after a move: a `HEAD` of each object whatever the list says (gone or changed is proved by it alone), the list for "there". */
    fun lookAfter(expected: Map<String, Fingerprint>, tags: Map<String, String> = emptyMap()): Map<String, CopyLook>

    /** The phone is still on an unmetered network (the check uses no other). */
    fun unmetered(): Boolean

    /** Ends every request of the session and wipes its keys. */
    fun close()
}

/**
 * The bucket's side of a check and a move ([CopyReader] for a bucket destination): [BucketRead.Whole] becomes [CopyRead.Read] with the
 * entry's size and hash, how far it was read and the parts of a spot check, so the checker's comparison with the phone's original
 * decides, as it does for a drive's copy read in full (and for a spot check, its parts against the file's bytes there).
 * Every other answer keeps the photo: [BucketRead.NoHash] is [CopyRead.NoChecksum], [BucketRead.NotSame] is a copy of another size
 * (-1: no length is known of it), the rest as named. Leaving an unmetered network ends the check ([TargetUnavailable]). It reads only.
 *
 * [leaving]: the object ids this phone is about to take out of the cloud or has taken out ([BucketCopies.leaving]: a delete or an erase that
 * waits to be sent, and what the backup's list on this phone holds as deleted), asked **again at every read and every look**, the last one
 * before a move included. The cloud still lists such a copy as there until the delete is sent, and it is erased later: it is never vouched
 * for ([CopyRead.Missing], [CopyLook.MISSING]). Null (it cannot be read now): nothing is vouched for.
 */
class BucketCopyReader(
    override val destination: FreeUpDestination,
    private val session: BucketSession,
    private val leaving: () -> Set<String>?,
) : CopyReader, HashedLook, AutoCloseable {
    override fun prepare() {
        if (!session.unmetered()) throw TargetUnavailable("not on an unmetered network")
    }

    override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead {
        if (stop()) return CopyRead.Stopped
        if (!session.unmetered()) throw TargetUnavailable("not on an unmetered network")
        val away = leaving() ?: return CopyRead.NotChecked
        if (FreeUpRules.isLeaving(destPath, away)) return CopyRead.Missing
        val r = session.verify(destPath, expectedSize, stop)
        if (r == BucketRead.NotChecked) {
            // A read-back cut short by Stop, or by leaving the unmetered network, ends the check as it would before one.
            if (stop()) return CopyRead.Stopped
            if (!session.unmetered()) throw TargetUnavailable("not on an unmetered network")
        }
        return when (r) {
            // The name is the object's own (its id), so the record keeps `o/<id>` as its copy's path.
            is BucketRead.Whole -> CopyRead.Read(r.print, destPath.substringAfterLast('/'), r.tag, r.level, r.parts)
            BucketRead.Missing -> CopyRead.Missing
            is BucketRead.OtherSize -> CopyRead.OtherSize(r.size)
            BucketRead.NotSame -> CopyRead.OtherSize(-1)
            BucketRead.NoHash -> CopyRead.NoChecksum
            BucketRead.NotChecked -> CopyRead.NotChecked
        }
    }

    /** Without the hashes nothing is proved: every copy is "not checked". The mover asks [lookHashed]. */
    override fun look(copies: Map<String, Long>): Map<String, CopyLook> = copies.mapValues { CopyLook.NOT_CHECKED }

    override fun lookHashed(copies: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> {
        if (!session.unmetered()) throw TargetUnavailable("not on an unmetered network")
        return staying(copies.keys, session.look(copies, tags))
    }

    override fun lookQuick(copies: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> {
        if (!session.unmetered()) throw TargetUnavailable("not on an unmetered network")
        return staying(copies.keys, session.lookStrict(copies, tags))
    }

    override fun lookHashedAfter(copies: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> {
        if (!session.unmetered()) return copies.mapValues { CopyLook.NOT_CHECKED }
        return staying(copies.keys, session.lookAfter(copies, tags))
    }

    /**
     * [looks] for [paths], with the queue asked after the cloud answered (a delete saved during the look counts): a copy that is leaving is
     * [CopyLook.MISSING] whatever the cloud said, and with the queue unreadable no copy is "there".
     */
    private fun staying(paths: Set<String>, looks: Map<String, CopyLook>): Map<String, CopyLook> {
        val away = leaving() ?: return paths.associateWith { CopyLook.NOT_CHECKED }
        return paths.associateWith { if (FreeUpRules.isLeaving(it, away)) CopyLook.MISSING else looks[it] ?: CopyLook.NOT_CHECKED }
    }

    override fun close() = session.close()
}
