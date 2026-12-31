package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFailure
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.SealedBucketInternal
import com.markfoundry.sealedbucket.backup.cloud.library.BucketReads
import com.markfoundry.sealedbucket.backup.cloud.library.ChunkedObject
import com.markfoundry.sealedbucket.backup.cloud.library.CloudChunks
import com.markfoundry.sealedbucket.backup.cloud.library.CloudOriginals
import com.markfoundry.sealedbucket.backup.cloud.library.CloudReader
import com.markfoundry.sealedbucket.backup.cloud.library.ListUnreachable
import com.markfoundry.sealedbucket.backup.cloud.library.OpenWhy
import com.markfoundry.sealedbucket.backup.cloud.library.RangeFetch
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreWhy
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/** The bucket as a restore reads it (design 2): the session's check and network rule, an original's head, and windows of its chunks. */
interface BucketReader {
    fun check(): CloudReader.RepoCheck

    /** Null when a request may go now ([allowMetered]: mobile data was allowed for this restore). */
    fun gate(allowMetered: Boolean): OpenWhy?

    /** The head of `o/<id>` whose list entry says [listedSize] ([CloudChunks.head]). */
    fun head(id: String, listedSize: Long): ChunkedObject

    /** Chunks [first] to `first + count - 1` of [obj], each opened and handed to [sink] in order ([CloudChunks.window]). */
    fun window(obj: ChunkedObject, first: Long, count: Int, sink: (index: Long, plain: ByteArray, length: Int) -> Unit)
}

/** The real [BucketReader]: [CloudChunks] over a read-only session of its own (the restore worker's, never a screen's). It holds no way to write. */
@SealedBucketInternal
class ChunkBucket(private val reader: CloudReader, private val reads: BucketReads = reader.reads) : BucketReader {
    override fun check() = reader.check()

    override fun gate(allowMetered: Boolean) = reader.gate(allowMetered)

    override fun head(id: String, listedSize: Long) = CloudChunks.head(reader, id, listedSize, fetch(id))

    override fun window(obj: ChunkedObject, first: Long, count: Int, sink: (Long, ByteArray, Int) -> Unit) = CloudChunks.window(reader, obj, first, count, fetch(obj.idHex), sink)

    /** The id a backup gives [source] under this session's key (tier B of [LocalMatch]). */
    fun idOf(source: BackupSource): String = reader.withKeys { CloudKeys.hex(it.id(source.key, source.sizeBytes, source.modifiedMs)) }

    private fun fetch(id: String) = RangeFetch { from, to -> reads.getRanged("o/$id", from, to) }
}

/** The ledger of the destination the restore reads from (design 3.6). */
interface LedgerSide {
    fun records(): Map<String, BackupRecord>

    /** Throws [LedgerFull] when the phone has no room for it. */
    fun record(record: BackupRecord)
}

/** [BackupLedger]'s rows of [targetId], as a restore reads and writes them. */
class LedgerOf(private val ledger: BackupLedger, private val targetId: String) : LedgerSide {
    override fun records() = ledger.records(targetId)

    override fun record(record: BackupRecord) = ledger.record(targetId, record)
}

/** Why a run is asked to end now: the user's Stop, Android (a time limit, the app closed), or the network that went away. */
enum class RestoreStop(val status: RestoreStatus) {
    USER(RestoreStatus.STOPPED),
    SYSTEM(RestoreStatus.PAUSED_SYSTEM),
    NETWORK(RestoreStatus.PAUSED_NETWORK),
}

/**
 * The restore (design 3.5), one item at a time over the ports: **match** ([LocalMatch]); **room** (the file plus [RESERVE_BYTES]); a hidden
 * **pending row**, its Uri saved before a byte is written; **fetch** in windows of whole chunks, each chunk opened with its own counter and
 * flag, written at its offset and hashed, synced every [syncEvery] bytes with the count saved; **verify** (the authenticated length, the last
 * chunk, and the file's SHA-256 against the one recorded at backup); the file's own **date** on the hidden file; **publish** only then (a
 * failure deletes the hidden row, so no unverified file is ever shown; a shown file is never deleted); **record** the ledger row that points
 * the new file at the object already in the bucket, so the next backup uploads nothing for it (design 3.6). Each step is saved in [queue] before the next begins, so a kill resumes where it was: a resumed file is cut to
 * what was synced and its prefix hashed again **from the phone**. Never while a backup runs ([running], owner decision 8). Read-only on the
 * bucket. Blocking: off the main thread. Logs counts and enum names only.
 */
class RestoreEngine(
    private val queue: RestoreQueueFile,
    private val bucket: BucketReader,
    private val phone: PhoneSide,
    private val ledger: LedgerSide,
    /** The list's entry of an id (names come from here, never from the queue); null when the list no longer names it. */
    private val entryOf: (String) -> CloudEntry?,
    /** The id a backup gives a library file now ([ChunkBucket.idOf]). */
    private val idOf: (BackupSource) -> String,
    /** Asked before each item and each window: non-null ends the run now, for that reason. */
    private val stop: () -> RestoreStop? = { null },
    private val running: BackupRunning = BackupRunning.global,
    private val now: () -> Long = System::currentTimeMillis,
    /** Told after every save (the card, the notification): counts only. */
    private val onState: (RestoreState) -> Unit = {},
    private val window: Int = CloudChunks.PHOTO_WINDOW,
    private val syncEvery: Long = SYNC_EVERY,
    private val log: CoreLog = CoreLog.None,
    /** Asked when the list does not name an id: it was deleted from the backup on purpose ([RestoreList.deleted]), which is said in its own words. */
    private val deletedOnPurpose: (String) -> Boolean = { false },
) {
    /** The run ends now with [status] (the item is not failed: Continue goes on from where it is). */
    private class Halt(val status: RestoreStatus, val refused: CloudWhy? = null, val needBytes: Long = 0) : Exception()

    /** A write to the phone that did not take (anything but a full disk or an interrupt): the item could not be written. */
    private class NotWritten(cause: IOException) : IOException("the phone did not take the file", cause)

    /** The queue file could not be saved (a full phone): nothing more may happen, since a kill would not know it had. */
    private class QueueNotSaved(cause: IOException) : RuntimeException("the restore queue could not be saved", cause)

    /** The queue was removed under the run (Clear, Stop using): nothing more happens, and nothing is said. */
    private class QueueForgotten : RuntimeException("the restore queue was removed")

    private lateinit var data: QueueData
    private var match: LocalMatch? = null

    /** Runs the queue as far as it goes and answers the state it ended in. A queue that is not going (stopped, paused, done) is left as it is. */
    fun run(): RestoreState {
        data = queue.load() ?: return RestoreState()
        if (data.status != RestoreStatus.GOING) return data.state()
        if (!running.tryEnter()) {
            // A backup is inside its work: nothing is read, and the card offers Continue once it ends.
            log.i(TAG, "run: a backup is going, paused")
            return end(RestoreStatus.PAUSED_BACKUP)
        }
        try {
            return try {
                go()
            } catch (h: Halt) {
                end(h.status, h.refused, h.needBytes)
            } catch (e: InterruptedIOException) {
                // The session was closed under a look-up (a key, the list): a stop. Every step so far is saved.
                end(stopped())
            } catch (e: IOException) {
                // A look-up of the list or the phone failed outside a step: nothing is decided, Continue goes on from here. A refusal stops with
                // its words; a list the network did not let be read pauses for the network; anything else is a pause.
                when (e) {
                    is CloudFailure -> end(RestoreStatus.REFUSED, refused = e.why)
                    is ListUnreachable -> end(RestoreStatus.PAUSED_NETWORK)
                    else -> end(RestoreStatus.PAUSED_SYSTEM)
                }
            }
        } catch (e: QueueForgotten) {
            // Clear or Stop using took the queue while this run was busy: it is not made again, and this run's end is nobody's to show.
            log.i(TAG, "run: the queue was removed, ended")
            return RestoreState()
        } catch (e: QueueNotSaved) {
            // What the file says stays as it was; the run ends here, as no room (the phone could not take a small file).
            log.w(TAG, "run: the queue could not be saved")
            return data.state().copy(status = RestoreStatus.NO_ROOM, needBytes = need(0).coerceAtLeast(1))
        } finally {
            running.exit()
        }
    }

    private fun go(): RestoreState {
        sweepOrphans()
        sweepUntracked()
        // The network rule first: the check's own requests do not go over mobile data this restore was not allowed (or while offline).
        gate()
        when (val c = bucket.check()) {
            is CloudReader.RepoCheck.Ok -> Unit
            is CloudReader.RepoCheck.Refused -> throw Halt(RestoreStatus.REFUSED, refused = c.why)
            CloudReader.RepoCheck.Unreachable -> throw Halt(RestoreStatus.PAUSED_NETWORK)
            CloudReader.RepoCheck.Closed -> throw Halt(stopped())
        }
        match = LocalMatch(phone, ledger.records(), idOf)
        for (index in data.items.indices) {
            if (data.items[index].step.ended) continue
            stop()?.let { throw Halt(it.status) }
            item(index)
        }
        log.i(TAG, "run: done, ${data.items.size} items")
        return end(RestoreStatus.DONE)
    }

    // ------------------------------------------------------------------------------------------------------------- one item

    private fun item(index: Int) {
        val q = data.items[index]
        if (q.step == Step.PUBLISHED) {
            return when (val s = look(q.uri!!)) {
                // The ledger row only for the file exactly as its publish showed it: one edited since is not the object's bytes any more.
                is RowState.Published -> if (q.shown?.same(s.row) == true && s.row.sizeBytes == q.size) record(index, s.row) else shownChanged(index)
                // Published, then removed by someone else before its ledger row was written: it was restored all the same.
                RowState.Gone -> set(index) { it.copy(step = Step.RESTORED) }
                // Published is saved only after the publish: a row that is still hidden was never shown, and is checked again from its bytes.
                is RowState.Pending -> set(index) { it.copy(step = Step.WRITING, done = it.size) }.also { item(index) }
            }
        }
        // The list no longer names it: a hidden row of it goes, nothing is shown.
        val entry = entryOf(q.id)?.takeIf { it.size == q.size }
            ?: return fail(index, q.uri, if (deletedOnPurpose(q.id)) RestoreWhy.DELETED_FROM_BACKUP else RestoreWhy.MISSING)
        when (q.step) {
            Step.WAITING -> fresh(index, entry)
            Step.WRITING -> resume(index, entry)
            else -> Unit
        }
    }

    private fun fresh(index: Int, entry: CloudEntry) {
        when (val found = matcher().find(entry)) {
            is Found.Here -> return here(index, entry, found)
            Found.InTrash -> return set(index) { it.copy(step = Step.IN_TRASH) }
            Found.CannotTell -> throw Halt(RestoreStatus.CANNOT_TELL)
            Found.NotHere, Found.NeedsDownload -> Unit
        }
        room(entry.size)
        gate()
        val obj = try {
            bucket.head(entry.id, entry.size)
        } catch (e: IOException) {
            return failure(index, null, e)
        }
        val uri = try {
            phone.create(entry)
        } catch (e: PhoneFull) {
            throw Halt(RestoreStatus.NO_ROOM, needBytes = need(entry.size).coerceAtLeast(1))
        } catch (e: IOException) {
            return fail(index, null, RestoreWhy.NOT_WRITTEN)
        }
        try {
            set(index) { it.copy(step = Step.WRITING, uri = uri, done = 0) }
        } catch (e: QueueNotSaved) {
            throw forgetRow(uri, e)
        } catch (e: QueueForgotten) {
            throw forgetRow(uri, e)
        }
        fetch(index, entry, obj, uri, 0)
    }

    /** A file a kill or a pause left part way: the row as it is now decides. */
    private fun resume(index: Int, entry: CloudEntry) {
        val q = data.items[index]
        val uri = q.uri ?: return restart(index, entry)
        when (val s = look(uri)) {
            RowState.Gone -> return restart(index, entry)
            // Only this engine publishes, and only after the checks: the kill came before the step (and the row as shown) was saved. What
            // the row holds now may be an edit made since, so it gets no ledger row: the next backup uploads it once more, never a loss.
            is RowState.Published -> return shownChanged(index)
            is RowState.Pending -> if (s.length < q.done) {
                // Less is there than was synced: the row is not what was written. It goes, and the file starts again.
                drop(uri)
                return restart(index, entry)
            }
        }
        // An entry with no hash has nothing to check a kept part against: it is fetched again whole (as is a count that is not a chunk's end).
        val from = if (entry.sha256 == null || (q.done % CloudChunks.CHUNK != 0L && q.done != entry.size)) 0 else q.done
        room(entry.size - from)
        gate()
        val obj = try {
            bucket.head(entry.id, entry.size)
        } catch (e: IOException) {
            return failure(index, uri, e)
        }
        fetch(index, entry, obj, uri, from)
    }

    private fun restart(index: Int, entry: CloudEntry) {
        set(index) { it.copy(step = Step.WAITING, uri = null, done = 0) }
        fresh(index, entry)
    }

    /** Fetches [obj] into the pending row [uri] from byte [from] (a whole number of chunks), then verifies and publishes it. */
    private fun fetch(index: Int, entry: CloudEntry, obj: ChunkedObject, uri: String, from: Long) {
        val digest = MessageDigest.getInstance("SHA-256")
        var written = from
        var length = -1L
        try {
            val file = onPhone { phone.open(uri) } ?: return restart(index, entry)
            file.use { f ->
                // What a kill left past the synced bytes is not trusted; what is kept is hashed again as the phone holds it.
                onPhone {
                    f.cut(from)
                    if (from > 0) f.read().use { hashPrefix(it, from, digest) }
                }
                var synced = from
                // A file kept whole needs no chunk again; a new one (an empty file too) fetches every chunk, so each is checked.
                var first = if (from > 0 && from >= obj.size) obj.chunkCount else from / CloudChunks.CHUNK
                while (first < obj.chunkCount) {
                    // What is synced is saved already: the rest of the window in hand is fetched again after Continue.
                    stop()?.let { throw Halt(it.status) }
                    gate()
                    bucket.window(obj, first, window) { i, plain, n ->
                        onPhone { f.write(i * CloudChunks.CHUNK, plain, 0, n) }
                        digest.update(plain, 0, n)
                        written = i * CloudChunks.CHUNK + n
                    }
                    first += window
                    if (written - synced >= syncEvery || first >= obj.chunkCount) {
                        onPhone { f.sync() }
                        synced = written
                        set(index) { it.copy(done = synced) }
                    }
                }
                length = onPhone { f.length() }
            }
        } catch (e: IOException) {
            return failure(index, uri, e)
        }
        // The checks: every chunk opened with its own counter and the last one with the last flag (CloudChunks); the length the object's own
        // block says; and the file's hash, as recorded when it was backed up.
        if (written != obj.size || length != obj.size) return fail(index, uri, RestoreWhy.DAMAGED)
        val sha = CloudKeys.hex(digest.digest())
        val recorded = entry.sha256
        if (recorded != null) {
            if (!sha.equals(recorded, ignoreCase = true)) return fail(index, uri, RestoreWhy.DAMAGED)
        } else {
            // Tier D: an entry with no hash is compared with the phone's files now, before anything is shown.
            when (val found = matcher().matchDownloaded(entry, sha)) {
                is Found.Here -> {
                    drop(uri)
                    return here(index, entry, found)
                }
                Found.InTrash -> {
                    drop(uri)
                    return set(index) { it.copy(step = Step.IN_TRASH, uri = null, done = 0) }
                }
                Found.CannotTell -> throw Halt(RestoreStatus.CANNOT_TELL)
                Found.NotHere, Found.NeedsDownload -> Unit
            }
        }
        publish(index, entry)
    }

    private fun publish(index: Int, entry: CloudEntry) {
        val uri = data.items[index].uri!!
        keepDate(index, entry, uri)
        val row = try {
            phone.publish(uri)
        } catch (e: IOException) {
            // It may have been published all the same: the row says.
            (look(uri) as? RowState.Published)?.row ?: return fail(index, uri, RestoreWhy.NOT_WRITTEN)
        }
        if (row.sizeBytes != entry.size) return shownUnlike(index)
        set(index) { it.copy(step = Step.PUBLISHED, done = entry.size, shown = Shown.of(row)) }
        record(index, row)
    }

    /**
     * The file's own date, set on the hidden file just before its publish ([PhoneSide.keepDate]): the date it was taken, or else when it was last
     * changed. A phone that refuses (or fails) fails nothing: the file is published with today's time, and the item says so
     * ([RestoreState.datesNotKept]). Saved before the publish, so a kill after it keeps the count right.
     */
    private fun keepDate(index: Int, entry: CloudEntry, uri: String) {
        val time = dateOf(entry)
        if (time <= 0) return
        val kept = try {
            phone.keepDate(uri, time)
        } catch (e: IOException) {
            // The port answers false rather than throw; a phone's failure is the same answer.
            false
        }
        val lost = !kept
        if (data.items[index].dateLost != lost) set(index) { it.copy(dateLost = lost) }
    }

    /**
     * Published, and the phone shows it with another size than the object's (the bytes passed every check before): it is **never deleted** (the
     * phone shows it) and gets no ledger row, so nothing is said to be backed up that may not be. Counted as not written.
     */
    private fun shownUnlike(index: Int) {
        log.w(TAG, "publish: the file is shown with another size, kept as it is")
        set(index) { it.copy(step = Step.FAILED, why = RestoreWhy.NOT_WRITTEN, uri = null, done = 0) }
    }

    /**
     * Restored and shown, but the file may not be the object's bytes any more (it changed since its publish, or the publish was not saved before a
     * kill): it gets **no ledger row**, so the next backup uploads it as a new file. A second copy in the bucket, never an edit left out.
     */
    private fun shownChanged(index: Int) {
        log.i(TAG, "item: shown before a kill and not as it was then, no ledger row")
        set(index) { it.copy(step = Step.RESTORED, done = it.size) }
    }

    /** Design 3.6: the new file maps to the object already in the bucket, so a backup finds it backed up and uploads nothing for it. */
    private fun record(index: Int, row: PublishedRow) {
        recordFile(data.items[index].id, row)
        set(index) { it.copy(step = Step.RESTORED, done = it.size) }
    }

    private fun here(index: Int, entry: CloudEntry, found: Found.Here) {
        // A file that is the object's bytes and has no ledger row gets one, so its own backup does not add a new id.
        found.newRow?.let { s -> write(BackupRecord(s.key, s.sizeBytes, s.modifiedMs, OBJECT_PREFIX + entry.id, now())) }
        set(index) { it.copy(step = Step.HERE, uri = null, done = 0) }
    }

    private fun recordFile(id: String, row: PublishedRow) = write(BackupRecord(row.key, row.sizeBytes, row.modifiedMs, OBJECT_PREFIX + id, now()))

    private fun write(r: BackupRecord) {
        // A stop asked while a look took long (a tier C hash): no row is written after it, since Stop using may have cleared the ledger meanwhile.
        stop()?.let { throw Halt(it.status) }
        try {
            ledger.record(r)
        } catch (e: LedgerFull) {
            throw Halt(RestoreStatus.NO_ROOM, needBytes = need(0).coerceAtLeast(1))
        }
        match?.recorded(r)
    }

    private fun matcher(): LocalMatch = match ?: LocalMatch(phone, ledger.records(), idOf).also { match = it }

    // ------------------------------------------------------------------------------------------------------------- failures

    private fun room(bytes: Long) {
        val need = need(bytes)
        if (need > 0) throw Halt(RestoreStatus.NO_ROOM, needBytes = need)
    }

    private fun need(bytes: Long): Long = bytes + RESERVE_BYTES - phone.freeBytes()

    private fun gate() {
        when (bucket.gate(data.allowMetered)) {
            null -> Unit
            OpenWhy.CLOSED -> throw Halt(stopped())
            else -> throw Halt(RestoreStatus.PAUSED_NETWORK)
        }
    }

    /**
     * What a failed read or write means: the phone's own failures are the phone's (no room stops the run, anything else fails the item as not
     * written); the bucket's are its reasons (a damaged or missing object fails the item; a refusal, answers that cannot be used, a stop and a
     * bucket that did not answer end the run, with the row and its synced bytes kept for Continue).
     */
    private fun failure(index: Int, uri: String?, e: IOException) {
        if (e is PhoneFull) throw Halt(RestoreStatus.NO_ROOM, needBytes = need(data.items[index].size - data.items[index].done).coerceAtLeast(1))
        if (e is NotWritten) return fail(index, uri, RestoreWhy.NOT_WRITTEN)
        val (why, refused) = CloudOriginals.reasonOf(e, closed = false)
        when (why) {
            OpenWhy.DAMAGED -> fail(index, uri, RestoreWhy.DAMAGED)
            OpenWhy.MISSING -> fail(index, uri, RestoreWhy.MISSING)
            OpenWhy.REFUSED -> throw Halt(RestoreStatus.REFUSED, refused = refused)
            OpenWhy.BAD_ANSWERS -> throw Halt(RestoreStatus.BAD_ANSWERS)
            OpenWhy.CLOSED -> throw Halt(stopped())
            // The bucket did not answer after its tries: a pause, never a failed item.
            else -> throw Halt(RestoreStatus.PAUSED_NETWORK)
        }
    }

    /** [block] on the phone: a full disk and an interrupt stay what they are, any other failure is [NotWritten], never a network one. */
    private inline fun <T> onPhone(block: () -> T): T = try {
        block()
    } catch (e: PhoneFull) {
        throw e
    } catch (e: InterruptedIOException) {
        throw e
    } catch (e: NotWritten) {
        throw e
    } catch (e: IOException) {
        throw NotWritten(e)
    }

    /** A run whose session was closed, or that was asked to end: as the stop says (Android's, when nothing says). */
    private fun stopped(): RestoreStatus = stop()?.status ?: RestoreStatus.PAUSED_SYSTEM

    private fun look(uri: String): RowState = try {
        phone.look(uri)
    } catch (e: IOException) {
        // MediaStore did not answer: nothing is decided about the row now.
        throw Halt(RestoreStatus.CANNOT_TELL)
    }

    /** The item failed: its hidden row is deleted first (one that will not go is kept to delete later), then the failure is saved. */
    private fun fail(index: Int, uri: String?, why: RestoreWhy) {
        if (uri != null) drop(uri)
        set(index) { it.copy(step = Step.FAILED, why = why, uri = null, done = 0) }
    }

    /** A row made just now whose Uri could not be saved: nothing would know of it after this run, so it goes now. Answers [e] to throw. */
    private fun forgetRow(uri: String, e: RuntimeException): RuntimeException {
        try {
            phone.delete(uri)
        } catch (_: IOException) {
            // Android removes a forgotten hidden row after about a week.
        }
        return e
    }

    private fun drop(uri: String) {
        try {
            phone.delete(uri)
        } catch (e: IOException) {
            data = data.copy(orphans = data.orphans + uri)
        }
    }

    private fun sweepOrphans() {
        if (data.orphans.isEmpty()) return
        val left = data.orphans.filter { uri ->
            try {
                if (phone.look(uri) is RowState.Pending) phone.delete(uri)
                false
            } catch (e: IOException) {
                true
            }
        }
        save(data.copy(orphans = left))
    }

    /** The phone removes the hidden rows a kill left between a create and the save of its Uri (only provable ones: [PhoneSide.sweepUntracked]). */
    private fun sweepUntracked() {
        val waiting = data.items.filter { it.step == Step.WAITING }
        if (waiting.isEmpty()) return
        val tracked = data.items.mapNotNullTo(HashSet()) { it.uri } + data.orphans
        try {
            phone.sweepUntracked(tracked, waiting.mapNotNull { entryOf(it.id) })
        } catch (e: IOException) {
            // Nothing was decided about any row: they stay, and Android removes forgotten hidden rows after about a week.
        }
    }

    private fun hashPrefix(input: InputStream, length: Long, digest: MessageDigest) {
        val buf = ByteArray(BUFFER)
        var left = length
        while (left > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("the kept part is shorter than it was")
            digest.update(buf, 0, n)
            left -= n
        }
    }

    // ------------------------------------------------------------------------------------------------------------- the queue

    private inline fun set(index: Int, change: (QueuedItem) -> QueuedItem) {
        save(data.copy(items = data.items.toMutableList().also { it[index] = change(it[index]) }))
    }

    private fun save(next: QueueData) {
        try {
            queue.save(next)
        } catch (e: QueueGone) {
            throw QueueForgotten()
        } catch (e: IOException) {
            throw QueueNotSaved(e)
        }
        data = next
        onState(next.state())
    }

    private fun end(status: RestoreStatus, refused: CloudWhy? = null, needBytes: Long = 0): RestoreState {
        save(data.copy(status = status, refused = refused, needBytes = needBytes))
        if (status != RestoreStatus.DONE) log.i(TAG, "end: $status")
        return data.state()
    }

    companion object {
        /** Free space a restore leaves on the phone beyond the file. */
        const val RESERVE_BYTES = 1L shl 30

        /** A file being written is synced, and its count saved, at least this often. */
        const val SYNC_EVERY = 64L shl 20

        /** The time a restored file is given before its publish: the date it was taken, else when it was last changed; 0 for none. */
        fun dateOf(entry: CloudEntry): Long = if (entry.takenMs > 0) entry.takenMs else entry.modifiedMs.coerceAtLeast(0)

        private const val OBJECT_PREFIX = "o/"
        private const val BUFFER = 256 * 1024
        private const val TAG = "RestoreEngine"
    }
}
