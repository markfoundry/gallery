package com.markfoundry.sealedbucket.backup.cloud

import com.markfoundry.sealedbucket.backup.BackupEndings
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.Deletions
import com.markfoundry.sealedbucket.backup.KeyedTarget
import com.markfoundry.sealedbucket.backup.StoredCopy
import com.markfoundry.sealedbucket.backup.TargetEntry
import com.markfoundry.sealedbucket.backup.TargetFile
import com.markfoundry.sealedbucket.backup.TargetFileTooBig
import com.markfoundry.sealedbucket.backup.UploadSlots
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.sealedbucket.net.SigV4
import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.security.MessageDigest

/** Makes the thumbnail of a photo or a video frame, as JPEG bytes (about 320 px on the long side); null when it cannot. */
fun interface ThumbnailMaker {
    fun make(source: BackupSource): ByteArray?
}

/** Where a bucket backup goes: the endpoint host, the bucket and the folder prefix (`""` or `name/`). */
@SealedBucketInternal
class CloudDestination(val host: String, val bucket: String, val prefix: String)

/**
 * A backup destination in an S3-compatible bucket, behind [com.markfoundry.sealedbucket.backup.BackupTarget]
 * (spec/FORMAT.md): each file is encrypted on the phone as it streams out, uploaded in parts (one buffered per upload),
 * given an id worked out from its key, size and modified time, and listed in the encrypted index. It never deletes anything
 * from the bucket. A bucket that cannot be used ends the run ([CloudUnavailable], [CloudFull]); a file that fails alone
 * fails alone. Up to [uploads] files are uploaded at once (13.11): every upload has its own key, stream and part buffer, and
 * what they share (the client, the index, the state, [lostIds]) is safe to use from several threads.
 */
@SealedBucketInternal
class BucketBackupTarget(
    private val s3: S3Client,
    private val keys: CloudKeys,
    private val code: CloudCode,
    private val index: CloudIndex,
    private val state: CloudState,
    private val thumbnails: ThumbnailMaker,
    private val isPrivate: (BackupSource) -> Boolean,
    destination: CloudDestination,
    private val now: () -> Long = System::currentTimeMillis,
    /** A segment of the index is stored after this many files; also at the end of a run. */
    private val flushEvery: Int = CloudIndex.FLUSH_EVERY,
    /** Objects no entry names that one check adopts at most; the check is not marked done while more are left. */
    private val adoptAtMost: Int = MAX_ADOPTED,
    /** Files uploaded at once (13.11), given when the run starts ([DEFAULT_UPLOADS] for a phone's run). */
    uploads: Int = 1,
    /** What the bucket holds by content ("Skip files already backed up", 13.14); null: off, every file is uploaded as before. */
    private val contents: ContentSource? = null,
    private val log: CoreLog = CoreLog.None,
    /**
     * Where a run reads what was deleted from the backup without fetching every segment again (the library's saved list). The same source as
     * [contents] unless "Skip files already backed up" is off; null: the index is read whole from the bucket.
     */
    private val listSource: ContentSource? = contents,
    /**
     * When the cloud library last found files in the bucket that no index segment names (0: it found none): the check of the index against the
     * bucket, which writes their entries, is then due in this run and does not wait for its seven days.
     */
    private val unlistedAt: () -> Long = { 0L },
    /**
     * Whether a file may be skipped as a copy of an object whose entry was made again from its block, after that object is read back and hashed
     * ([readBack]). **Off**: such a file is uploaded under its own id and gets a full entry, as before. On saves the upload, and leaves the file
     * held only by an entry marked rebuilt, which "Free up space" never vouches for (spec/LIBRARY_CHECK.md section 4).
     */
    private val readBackHolders: Boolean = false,
) : KeyedTarget {
    override val id: String = BackupTargetIds.cloud(destination.host, destination.bucket, destination.prefix)

    /** A bucket keeps no modified time of a file: the planner compares the ledger's size and time. */
    override val keepsModifiedTime: Boolean = false

    override fun freeBytes(): Long? = null

    override fun list(dir: List<String>): List<TargetEntry> = emptyList()

    override fun open(dir: List<String>, entry: TargetEntry): InputStream? = null

    override fun startFile(dir: List<String>, tempName: String): TargetFile = throw UnsupportedOperationException("a bucket files each photo by its source")

    override fun delete(dir: List<String>, name: String): Boolean = false

    override val uploadsAtOnce: Int = uploads.coerceIn(1, UploadSlots.MAX)

    /** The parts of the uploads in flight: [MIN_PART] each for every file under about 75 GB (13.11). */
    override val uploadMemoryBudget: Long = uploadsAtOnce.toLong() * MIN_PART

    /** The part buffer one upload of [source] holds; a file too big for its parts holds none (it is refused before it reads a byte). */
    override fun uploadMemory(source: BackupSource): Long =
        partSize(CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, source.sizeBytes)).takeIf { it <= MAX_PART }?.toLong() ?: 0L

    override fun halt(on: Boolean) = s3.halt(on)

    /** Ids and sizes found by one listing of `o/` (a reconcile, or a first run with no ledger row at all): answers "already there" without one request per file. */
    @Volatile private var listing: Map<String, Long>? = null

    /**
     * Part buffers of [MIN_PART] that uploads gave back, for the next ones. A buffer is made only when none is spare, so there are never more
     * than uploads ran at once. Guarded by itself.
     */
    private val spareParts = ArrayDeque<ByteArray>()

    /** Bytes of the part buffers made and not let go yet (held by an upload, or spare), and the most they came to: what 13.11 bounds. */
    private val partBytes = java.util.concurrent.atomic.AtomicLong()
    private val mostParts = java.util.concurrent.atomic.AtomicLong()
    internal val mostPartBytes: Long get() = mostParts.get()

    private fun takePart(capacity: Int): ByteArray {
        val spare = if (capacity > MIN_PART) null else synchronized(spareParts) { spareParts.removeFirstOrNull() }
        return spare ?: ByteArray(maxOf(capacity, MIN_PART)).also { mostParts.accumulateAndGet(partBytes.addAndGet(it.size.toLong())) { x, y -> maxOf(x, y) } }
    }

    private fun giveBack(buffer: ByteArray) {
        // A larger part (a file over about 75 GB) goes with its file: holding 64 MiB for the rest of the run is not worth a later allocation.
        val kept = buffer.size == MIN_PART && synchronized(spareParts) { spareParts.add(buffer) }
        if (!kept) partBytes.addAndGet(-buffer.size.toLong())
    }

    /**
     * Ids the index lists whose object is missing or the wrong length, and not written again by this run. What the last check found stays
     * here from the start, so a run that ends before it checks (a stop, a hold) neither forgets it nor says "nothing is lost". Uploads at once remove from it.
     */
    private val lostIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply { addAll(state.lostIds()) }

    /** Index segments that cannot be read, or numbers no segment carries: files may be missing from the list with them. */
    private var damagedSegments = state.damagedSegments()

    // ------------------------------------------------------------------------------------------------------ preflight

    override fun preflight() = startOfRun {
        verifyRepository()
        abortStale()
        flushLive()
    }

    /**
     * The names of the index segments this run has read; null before any read. Before each segment this run uploads, the ones listed since are read
     * and **an entry whose id has a tombstone in them is dropped** (spec/CLOUD_DELETE.md section 5.3): a file deleted on another device while this
     * run went on is not put back into the list by it. With nothing read yet (entries an earlier run left in the journal) every segment is looked at.
     */
    private var seenSegments: MutableSet<String>? = null

    /** What this run's own check of the index ([reconcile]) found deleted, by place; null when no check ran in this run. */
    private var deletedAtCheck: Map<String, Long>? = null

    /** Places a look before a segment upload found deleted since the run read the list ([deletedMeanwhile]). */
    private val late = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun deletedMeanwhile(): Map<String, Long> = HashMap(late)

    /** The time of the tombstone that decides each deleted id, as this run's read of the list said: an entry written for such an id is later than it. */
    private val deletedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Ids to send as a new copy whatever the bucket holds of them ("Back up again"). */
    private val again: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Ids this run wrote an entry for as a new copy, later than the tombstone it read: such an entry is not left out for a deletion seen earlier ([flushLive]). */
    private val sentAnew: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override fun backUpAgain(places: Set<String>) {
        for (p in places) p.removePrefix("o/").takeIf { p.startsWith("o/") && isObjectName(it) }?.let(again::add)
    }

    /**
     * When the entry of an upload is dated (spec/CLOUD_DELETE.md section 3.7): the phone's time, as ever, for an id no tombstone names; **later than the
     * tombstone, by the bucket's own clock**, for one that has one, so the new copy is live whatever this phone's clock says. With no time from the bucket
     * such an entry is not written: the file fails and is tried again.
     */
    private fun entryTime(hex: String): Long {
        val t = deletedAt[hex] ?: return now()
        val clock = s3.clock.nowMs() ?: throw IOException("the bucket gave no time")
        val at = maxOf(clock, if (t == Long.MAX_VALUE) t else t + 1)
        if (at == Long.MAX_VALUE) throw IOException("no time is left after the deletion")
        return at
    }

    /**
     * Stores the journal, without the entries of ids deleted since the list was read, **whichever look of this run read the tombstone**. A look that
     * fails stores nothing: the entries wait in the journal.
     */
    private fun flushLive() = synchronized(index) {
        if (index.pendingCount() > 0) {
            val seen = seenSegments ?: HashSet<String>().also { seenSegments = it }
            val gone = index.newTombstones(seen)
            for ((id, at) in gone) late.merge("o/$id", at, ::maxOf)
            // Every deletion seen since the list was read, not this look's alone: an upload may end after the look that read its id's tombstone, and its
            // entry (dated by this phone) would then be stored by a flush that does not read that segment again.
            val dead = late.keys.mapTo(HashSet(gone.keys)) { it.removePrefix("o/") }.apply { removeAll(sentAnew) }
            if (dead.isNotEmpty()) log.i("BucketBackupTarget", "flush: entries left out for ids deleted meanwhile=${index.drop(dead)}")
        }
        index.flush()
    }

    /**
     * What the bucket's list says was deleted from the backup, read once a run before the first upload: through the library's saved list when there
     * is one (only the new segments are fetched), else every segment from the bucket. Damage in the list does not stop the run; a list that cannot
     * be fetched does, as "cannot be reached", so nothing is uploaded on a guess.
     */
    override fun deletions(asked: Set<String>): Deletions = startOfRun {
        // The check of this very run read every segment a moment ago: it answers, unless a removed row asks whether its item is live again.
        deletedAtCheck?.takeIf { asked.isEmpty() }?.let { return@startOfRun Deletions(it) }
        val ids = asked.mapNotNullTo(HashSet()) { place -> place.removePrefix("o/").takeIf { place.startsWith("o/") && isObjectName(it) } }
        val saved = listSource?.deleted(ids)
        val through = listSource?.fetchedBytes() ?: 0
        if (saved != null) {
            raiseOverLines(saved.raises)
            seenSegments = HashSet(saved.segments)
            deletedAt.putAll(saved.deleted)
            Deletions(saved.deleted.mapKeys { "o/" + it.key }, saved.liveAt.mapKeys { "o/" + it.key }, through)
        } else {
            val read = index.read()
            raiseOverLines(read.raisesMarker)
            seenSegments = HashSet(read.names)
            for (d in read.deleted) deletedAt[d.tombstone.id] = d.tombstone.atMs
            Deletions(read.deleted.associate { "o/" + it.tombstone.id to it.tombstone.atMs }, read.entries.filter { it.id in ids }.associate { "o/" + it.id to it.atMs }, through + read.bytes)
        }
    }

    /** The preflight wrote the key object again (the folder was wiped or replaced) after the plan was made from what the ledger said. */
    private var replan = false

    override fun needsReplan(): Boolean = replan

    /** The bucket's repository was looked at in this run, and is this phone's (see [verifyRepository]). */
    private var verified = false

    /** The repository was refused (a newer format, or a key object this phone's key does not open): nothing may be written into the bucket for the rest of the run. */
    private var repositoryRefused = false

    /**
     * What a bucket must be before anything is read from it or written to it: usable (a listing of one key is the first request: it needs only
     * the right to list, answers with an error text a clock or a key can be told from, and tells a missing bucket from a missing object), not
     * of a newer format, and holding a key object this phone's key opens. Done once a run, **before** the index is read or the objects are
     * listed, so a bucket of someone else's costs three requests and not hundreds of reads that cannot open.
     */
    private fun verifyRepository() {
        if (verified) return
        try {
            s3.list("", maxKeys = 1)
            val marker = s3.getMarker()
            val repo = marker?.let(CloudRepo::parseRepo)
            // Only the repository's version is a reason to stop here. Its `check` says nothing that opening the key object does not say better,
            // so a check that does not match (a changed or damaged repo.json) never blocks a backup: opening `k` with this phone's key is the test.
            if (marker != null && CloudRepo.isNewer(marker)) throw CloudUnavailable(CloudWhy.NEWER_FORMAT)
            checkKeyObject()
            // The key object opens to this phone's key, so this is our repository: a marker that is missing, hidden or damaged is written again (a new phone's
            // look at the folder tells a repository from files of someone else's by it), and read back.
            // The version written is never lower than the bucket said (its marker's text, or a line of format 2 in its index), so the index is read first.
            if (repo?.isFor(code) != true) {
                val version = CloudRepo.repairVersion(marker, index.read().raisesMarker, state.format())
                // The read took a while: a marker another device wrote meanwhile is not written over. This run goes on (the key object opened), and the next one looks again.
                if (java.util.Arrays.equals(marker, s3.getMarker())) writeMarker(version) else log.w("BucketBackupTarget", "verify: the marker changed while the list was read, left as it is")
            } else {
                state.sawFormat(repo.version)
                goodMarker = marker.takeIf { repo.version < CloudFormat.MARKER_MAX }
            }
        } catch (e: CloudUnavailable) {
            if (e.why == CloudWhy.NEWER_FORMAT || e.why == CloudWhy.WRONG_CODE) repositoryRefused = true
            throw e
        }
        verified = true
    }

    /** The marker this run read when it was a good one that says 1: what [raiseOverLines] writes over, and only while it still reads the same. */
    private var goodMarker: ByteArray? = null

    /**
     * A good marker that says 1 over a list that holds a line of format 2 or later (a version 1 app wrote it over a bucket that holds deletions, or this
     * device saw it say 2 before) is raised again, so older apps refuse the bucket and do not bring deleted items back (spec/CLOUD_DELETE.md sections 4 and
     * 16). Made right after a read of the list in this run, with the same informational read-back as any repair; a marker that changed since is left.
     */
    private fun raiseOverLines(raises: Boolean) {
        val was = goodMarker ?: return
        if (!raises && state.format() < CloudFormat.MARKER_MAX) return
        goodMarker = null
        try {
            if (java.util.Arrays.equals(was, s3.getMarker())) writeMarker(CloudFormat.MARKER_MAX)
        } catch (e: IOException) {
            endsTheRun(e)
            log.w("BucketBackupTarget", "raise: the marker could not be raised now, the run goes on")
        }
    }

    /**
     * The marker is informational ([CloudRepo.parseRepo]): it is written again and read back, and a read-back that is not what was written (a caching proxy or a provider
     * that serves the old text for a while) is **logged and no more**: opening the key object is the test of the repository, never this. A read-back that cannot be made
     * is the same, unless it ends the run for a reason of its own (a stop, a withdrawn consent).
     */
    private fun writeMarker(version: Int) {
        // A 2 carries when it was raised, by the bucket's own clock (every request so far gave it); none when the bucket gave no time.
        s3.put("repo.json", CloudRepo.repoJson(code, version, s3.clock.nowMs()))
        state.sawFormat(version)
        goodMarker = null
        try {
            if (s3.getMarker()?.let(CloudRepo::parseRepo)?.isFor(code) != true) log.w("BucketBackupTarget", "writeMarker: the marker read back is not the one written, the run goes on")
        } catch (e: IOException) {
            endsTheRun(e)
            log.w("BucketBackupTarget", "writeMarker: the marker could not be read back, the run goes on")
        }
    }

    /**
     * The key object must still open to **this phone's** master key. One that does not (a different backup, a changed object) ends the run;
     * one that is gone is written again from the phone's own master and read back, since nothing else can open the files without it.
     */
    private fun checkKeyObject() {
        val master = keys.master()
        try {
            // A master of zeros opens to a key anyone can derive: nothing is read, uploaded or written under it, and a key object that wraps it is not "the same".
            if (!CloudRepo.usable(master)) throw CloudUnavailable(CloudWhy.NO_SECRETS)
            var obj = s3.getKeyObject()
            if (obj == null) {
                // The key object is gone: the folder was wiped or replaced, and the ledger and the index describe objects that may not be there. The check of the
                // index against the bucket (weekly) is due **now**: the engine plans again once the preflight is done ([needsReplan]), and a kill before that keeps
                // it due (recorded before the write).
                state.clearReconciled()
                // The numbers of the segments that were there are gone with them: the next segment is numbered from what the bucket holds now, not from where this phone was.
                state.restartSequence()
                replan = true
                s3.put("k", CloudRepo.wrapMaster(code, master))
                obj = s3.getKeyObject() ?: throw CloudUnavailable(CloudWhy.WRONG_CODE)
            }
            val opened = try {
                CloudRepo.unwrapMaster(code, obj)
            } catch (_: CloudCryptoException) {
                throw CloudUnavailable(CloudWhy.WRONG_CODE)
            }
            val same = MessageDigest.isEqual(opened, master)
            opened.fill(0)
            if (!same) throw CloudUnavailable(CloudWhy.WRONG_CODE)
        } finally {
            master.fill(0)
        }
    }

    /**
     * Aborts the uploads a kill left (they are billed as storage): ours by the id this phone kept, and anyone else's only when a day old.
     * An upload that cannot be aborted is never a reason to stop: an answer in the 4xx range (not a rate limit) says the id is gone or
     * not ours, so it is forgotten; a busy or unreachable bucket keeps it for the next run, [ABORT_TRIES] times at most. A stop, a
     * withdrawn consent and a refused key still end the run.
     */
    private fun abortStale() {
        for ((name, uploadId) in state.all()) {
            try {
                s3.abort(name, uploadId)
                state.remove(name, uploadId)
            } catch (e: IOException) {
                if (!refused(e)) endsTheRun(e)
                if (refused(e) || state.abortFailed(name, uploadId) >= ABORT_TRIES) state.remove(name, uploadId)
            }
        }
        val cutoff = now() - FOREIGN_UPLOAD_AGE_MS
        try {
            for (u in s3.listUploads("o/")) if (u.initiatedMs in 1 until cutoff) s3.abort(u.key, u.uploadId)
        } catch (e: IOException) {
            // Another phone's old upload that cannot be listed or aborted now is tried again by the next run.
            if (!refused(e)) endsTheRun(e)
        }
    }

    /**
     * The bucket answered an abort or a listing of uploads with an error of the request's own (4xx, not a rate limit or a timeout): this key
     * may not do it, or the id is gone. Not a reason to refuse the run: the key was already shown to work by the requests before this one.
     */
    private fun refused(e: IOException): Boolean = e is S3Error && e.status in 400..499 && e.status != 408 && e.status != 429

    /** Rethrows [e] when it must end the run (a stop, a withdrawn consent); anything else is for the caller to weigh. */
    private fun endsTheRun(e: IOException) {
        val c = CloudErrors.classify(e)
        if (c is CloudFailure || c is InterruptedIOException) throw c
    }

    // --------------------------------------------------------------------------------------------------------- reconcile

    /**
     * Once in a while (never yet, or [RECONCILE_EVERY_MS] since the last time) the index is read and set beside the bucket's own list of
     * objects: what the index names and the bucket no longer holds is **lost** (the planner then queues the file again, if it is still
     * on the phone; [lostCount] says what stays missing), and an object the index does not name (a kill between the last byte and the
     * entry, or a segment that is gone) is added back from its own metadata block. Costs about one request per 1,000 files plus one per
     * segment. A bucket that cannot be asked right now (offline) only means it is not done this time.
     */
    override fun prepare(ledgerRows: Int) {
        // What an earlier check found missing stays in the words (and in the plan) until a later check or a new copy says otherwise.
        lostIds.clear()
        lostIds += state.lostIds()
        damagedSegments = state.damagedSegments()
        listing = null
        deletedAtCheck = null
        val last = state.reconciledAtMs()
        // Not due yet, unless the library has since seen files the list does not name: their entries are written now, not in up to a week.
        if (last != 0L && now() - last in 0 until RECONCILE_EVERY_MS && unlistedAt() <= last) return
        try {
            verifyRepository()
            reconcile()
        } catch (e: IOException) {
            // A bucket that refuses (a wrong key, a missing bucket) or a stop ends the run; one that cannot be reached right now is only not looked at this time.
            val c = CloudErrors.classify(e)
            if (c is CloudFailure || c is InterruptedIOException) throw c
        }
    }

    private fun reconcile() {
        val objects = s3.listAll("o/").associate { it.key.removePrefix("o/") to it.size }
        val read = index.read()
        // Warnings, not damage: counts only, nothing of a name.
        // Strays are warnings (counts only, never a name): an object under o/ or t/ whose name is not exactly 64 lower-case hex characters, one under x/ not exactly 32.
        val strayObjects = objects.keys.count { !isObjectName(it) }
        val strayThumbs = s3.listAll("t/").count { !isObjectName(it.key.removePrefix("t/")) }
        strays = Strays(read.strays, strayObjects, strayThumbs)
        if (read.duplicateSeqs > 0 || read.strays > 0 || strayObjects > 0 || strayThumbs > 0) {
            log.w("BucketBackupTarget", "reconcile: index segments sharing a number=${read.duplicateSeqs}, strays under x/=${read.strays}, under o/=$strayObjects, under t/=$strayThumbs")
        }
        // An id deleted from the backup is named too: an object of it still in the bucket (held, or not erased yet) is never made into an entry again, and
        // one that is gone is no loss, because only the entries of live ids are set beside the listing (spec/CLOUD_DELETE.md section 3.6).
        val named = read.entries.mapTo(HashSet()) { it.id }.also { ids -> read.deleted.mapTo(ids) { it.tombstone.id } }
        seenSegments = HashSet(read.names)
        deletedAtCheck = read.deleted.associate { "o/" + it.tombstone.id to it.tombstone.atMs }
        raiseOverLines(read.raisesMarker)
        val missing = read.entries.filter { objects[it.id] != CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, it.size) }.mapTo(LinkedHashSet()) { it.id }
        // Only a full entry counts as "indexed" for a file this run finds again: one made from an object's own block (a cut name, no hash) is written over by it.
        index.seed(read.entries.filterNot { it.rebuilt }.map { it.id })
        // In the bucket's own order, after the last object an earlier unfinished check looked at: objects looked at and left alone (someone else's, or not openable) are not read again.
        val from = state.adoptedUpTo()
        val todo = objects.keys.filter { it !in named && it > from && isObjectName(it) }.sorted()
        val batch = todo.take(adoptAtMost)
        val adopted = batch.count { adopt(it, objects.getValue(it)) }
        lostIds.clear()
        lostIds += missing
        // Objects no entry names after this check: the ones left for the next run, and the ones looked at (now or before) and left alone.
        val unnamed = objects.keys.count { it !in named && isObjectName(it) } - adopted
        // An object of a deleted id is named by its tombstone alone: the part of the list that cannot be read may hold the entry that put the file back.
        val heldDeleted = read.deleted.count { it.tombstone.id in objects }
        // A segment that does not open also leaves a gap (its number is unknown), so the larger of the two is the damage, not their sum. **It is damage
        // only while a file may be missing from the list with it**: once every object the bucket holds has an entry (the list's own, or one made
        // again from its block, now or by an earlier check), nothing is, and a gap that can never be filled is not said for ever.
        damagedSegments = if (unnamed == 0 && heldDeleted == 0) 0 else maxOf(read.unreadable, read.gaps.size) + read.badLines
        listing = objects
        replan = false
        // More objects than one run adopts: the check is not marked done, so the next run reads again and adopts the next ones (the index of the first is in a segment by then).
        state.setReconciled(now(), read.maxSeq + 1, lostIds, damagedSegments, done = todo.size <= adoptAtMost, adoptedUpTo = batch.lastOrNull() ?: "")
    }

    /** The strays the last check counted (see [reconcile]): objects under `x/`, `o/` and `t/` whose names are not the ones the format makes. A warning, counted and left alone. */
    data class Strays(val segments: Int, val objects: Int, val thumbnails: Int)

    internal var strays = Strays(0, 0, 0)
        private set

    /** Whether [name] is an object's own name: exactly 64 lower-case hex characters (an id). Anything else under `o/` or `t/` is a stray: a warning, never read. */
    private fun isObjectName(name: String): Boolean = CloudKeys.fromHex(name)?.size == CloudFormat.ID_BYTES

    /** An object of `o/` that no index entry names: its own metadata block says what it is (an object of someone else's, or one that does not open, is left alone). */
    private fun adopt(hex: String, length: Long): Boolean {
        val id = CloudKeys.fromHex(hex)?.takeIf { it.size == CloudFormat.ID_BYTES } ?: return false
        // Shorter than the header and the block: not an original of ours, and not worth a read.
        if (length < CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL)) return false
        val entry = metaOf(id, hex, length) ?: return false
        if (CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, entry.size) != length) return false
        // The block's own time and a mark: a full entry of this id, written by this or another phone, beats this one whatever the times (CloudEntry.merge).
        index.add(entry.copy(rebuilt = true))
        return true
    }

    /** What the object's authenticated metadata block says (one ranged read of its first [CloudFormat.dataStart] bytes), or null when it is not there or does not open. */
    private fun metaOf(id: ByteArray, hex: String, total: Long): CloudEntry? {
        // The answer's total must be the object's own length (the listing named it): a head read that says another length is not about this object.
        val first = s3.firstBytes("o/$hex", CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL), total) ?: return null
        return metaOf(id, first)?.takeIf { it.id == hex }
    }

    /** The entry the block of [head] (an object's first [CloudFormat.dataStart] bytes) opens to under this phone's key, or null when it does not open. */
    private fun metaOf(id: ByteArray, head: ByteArray): CloudEntry? {
        val master = keys.master()
        return try {
            Utf8.strict(CloudFormat.openMeta(master, id, head))?.let(CloudEntry::fromJson)
        } catch (_: CloudCryptoException) {
            null
        } finally {
            master.fill(0)
        }
    }

    /**
     * A ledger row is believed, except when the bucket's own list of objects is at hand (a first run, and a check every few days): then the
     * object must be in it **with the length this file makes**. That is what makes a ledger that belongs to an older repository, or to a bucket
     * whose objects are gone, queue its files again instead of skipping them all as "backed up".
     */
    override fun isThere(record: BackupRecord): Boolean {
        val id = record.destPath.removePrefix("o/")
        if (id in lostIds) return false
        val known = listing ?: return true
        return known[id] == CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, record.sizeBytes)
    }

    override fun lostCount(): Int = lostIds.size

    override fun damagedCount(): Int = damagedSegments

    override fun planned(pending: Int, ledgerRows: Int) {
        if (ledgerRows > 0 || pending == 0 || listing != null) return
        // No row at all: every id is looked for. One listing of the objects answers for all of them.
        listing = startOfRun { s3.listAll("o/").associate { it.key.removePrefix("o/") to it.size } }
    }

    // --------------------------------------------------------------------------------------------------- lost ledger

    /**
     * Is this file's object in the bucket already (a lost ledger, or a kill after the last byte and before the ledger write)? Its length
     * must be the one this file makes, **and** its own metadata block must open to this file's id, size and modified time: a same-length
     * object is not taken on its looks. A bucket that cannot be asked right now answers "no" (the file is then uploaded, which the same
     * id makes harmless); one that cannot be used at all ends the run.
     */
    override fun alreadyHas(source: BackupSource): Boolean {
        val id = keys.id(source.key, source.sizeBytes, source.modifiedMs)
        val hex = CloudKeys.hex(id)
        val expected = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, source.sizeBytes)
        // "Back up again": whatever the bucket holds of this id belongs to the deletion. A new copy is written, and it is what keeps the id from the purge.
        if (hex in again) return false
        try {
            return guarded {
                val known = listing
                val sameLength = if (known != null) known[hex] == expected else s3.head("o/$hex")?.length == expected
                val meta = if (sameLength) metaOf(id, hex, expected)?.takeIf { it.size == source.sizeBytes && it.modifiedMs == source.modifiedMs } else null
                if (meta != null) {
                    index.ensureIndexed(entryOf(source, hex, thumbnail = meta.thumbnail, sha256 = null))
                    lostIds.remove(hex)
                }
                meta != null
            }
        } catch (e: IOException) {
            if (e is CloudFailure || e is InterruptedIOException) throw e
            return false
        }
    }

    override fun pathFor(source: BackupSource): String = "o/" + CloudKeys.hex(keys.id(source.key, source.sizeBytes, source.modifiedMs))

    // ------------------------------------------------------------------------------------------------------- duplicates

    /** What the index said each object holds when this run read it (13.14); null: not read, so nothing is found by content. */
    @Volatile private var byContent: ContentIds? = null

    /** The objects this run uploaded, by the SHA-256 of what was sent (never by the hash read before), each with its size. */
    private val uploaded = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * The ids this run started to write. What the list read before the run says such an object holds is not what it holds now (the file may have
     * been written over in place, keeping its id): it is answered by [uploaded] alone. Marked before the first byte goes, so no look in between
     * finds it neither lost nor marked.
     */
    private val written = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** What this run's uploads stored, by object id, until the engine takes each for its ledger row ([storedAs]). */
    private val stored = java.util.concurrent.ConcurrentHashMap<String, StoredCopy>()

    override fun storedAs(source: BackupSource): StoredCopy? = stored.remove(CloudKeys.hex(keys.id(source.key, source.sizeBytes, source.modifiedMs)))

    override fun readContents(): Boolean {
        byContent = contents?.read()
        return byContent != null
    }

    /** What this run read back from objects the index has no hash for ([readBack]): the SHA-256 of what each one holds. */
    private val learned = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * An object of this run's uploads, or one the index names with these bytes, that is not lost and is whole now: the listing's length when the run has
     * one, else a `HEAD` of the exact length, as a commit asks of an upload before its row is written. A bucket that cannot be asked now answers none
     * (the file is then uploaded); one that cannot be used at all ends the run. A file whose own object the check found lost has none: it is uploaded
     * under its own id, which puts the loss right (section 5). An object this run wrote is never taken on the list's word ([written]).
     */
    override fun holderOf(source: BackupSource, sha256: String): String? {
        if (CloudKeys.hex(keys.id(source.key, source.sizeBytes, source.modifiedMs)) in lostIds) return null
        val size = source.sizeBytes
        uploaded[sha256]?.let { (hex, s) -> if (s == size) return "o/$hex" }
        val expected = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size)
        try {
            for ((hex, s) in byContent?.holders(sha256).orEmpty()) {
                if (s != size || hex in lostIds || hex in written) continue
                val whole = guarded { listing?.let { it[hex] == expected } ?: (s3.head("o/$hex")?.length == expected) }
                if (whole) return "o/$hex"
            }
            // An entry with no hash (made again from an object's block, or written for a file found again) says nothing of its bytes. One of exactly
            // this size may hold them: it is read back, checked chunk by chunk and hashed, which costs a download of the size of the upload it may
            // save, and the list is told what it holds, so no run reads it again.
            if (readBackHolders && size in 1..READ_BACK_MAX) {
                for (hex in byContent?.unhashed(size).orEmpty().take(READ_BACK_TRIES)) {
                    if (hex in lostIds || hex in written) continue
                    val holds = learned[hex] ?: guarded { readBack(hex, size) }?.also { learned[hex] = it } ?: continue
                    if (holds == sha256) return "o/$hex"
                }
            }
        } catch (e: IOException) {
            if (e is CloudFailure || e is InterruptedIOException) throw e
        }
        return null
    }

    /**
     * The SHA-256 of what `o/<hex>` holds, when it is a whole original of ours of [size] bytes of content: its head, then every chunk in windows of
     * [READ_BACK_CHUNKS], each opened under its own key and counter (a chunk that does not open, a cut object or an answer that is not the range asked
     * ends it). The entry of its block goes into the journal again **with that hash** (still marked rebuilt: its name may be cut), so the merged
     * list has the hash from now on. Null when the object is not there, is another length, or does not open.
     */
    private fun readBack(hex: String, size: Long): String? {
        val id = CloudKeys.fromHex(hex)?.takeIf { it.size == CloudFormat.ID_BYTES } ?: return null
        val total = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, size)
        val name = "o/$hex"
        val head = s3.firstBytes(name, CloudFormat.dataStart(CloudFormat.KIND_ORIGINAL), total) ?: return null
        val block = metaOf(id, head)?.takeIf { it.id == hex && it.size == size } ?: return null
        val sha = MessageDigest.getInstance("SHA-256")
        val step = READ_BACK_CHUNKS.toLong() * CloudFormat.chunkSize(CloudFormat.KIND_ORIGINAL)
        try {
            var at = 0L
            while (at < size) {
                val end = minOf(size, at + step) - 1
                val plain = CloudRanged.read(keys, id, head, at, end) { from, to -> s3.getRanged(name, from, to) }
                sha.update(plain)
                plain.fill(0)
                at = end + 1
            }
        } catch (_: CloudCryptoException) {
            return null
        }
        val holds = CloudKeys.hex(sha.digest())
        index.add(block.copy(rebuilt = true, sha256 = holds))
        log.i("BucketBackupTarget", "readBack: an object the list had no hash for was read back and hashed")
        return holds
    }

    private fun entryOf(source: BackupSource, hex: String, thumbnail: Boolean, sha256: String?) = CloudEntry(
        id = hex, name = source.name, folder = source.relativePath, mime = source.mime, size = source.sizeBytes, modifiedMs = source.modifiedMs,
        takenMs = source.dateMs, width = source.width, height = source.height, privateFolder = isPrivate(source), sha256 = sha256, thumbnail = thumbnail, atMs = now(),
    )

    // ------------------------------------------------------------------------------------------------------- upload

    override fun startFile(source: BackupSource): TargetFile = guarded {
        val id = keys.id(source.key, source.sizeBytes, source.modifiedMs)
        val total = CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, source.sizeBytes)
        val part = partSize(total)
        if (part > MAX_PART) throw TargetFileTooBig("the file needs parts of $part bytes")
        // The thumbnail is made first, so the metadata can say whether there is one; failing to make it never fails the photo.
        val thumb = try {
            thumbnails.make(source)
        } catch (e: RuntimeException) {
            null
        }
        written += CloudKeys.hex(id)
        Upload(source, id, total, part, thumb)
    }

    private inner class Upload(val source: BackupSource, val id: ByteArray, val total: Long, val part: Int, thumb: ByteArray?) : TargetFile {
        private val hex = CloudKeys.hex(id)
        private val objectName = "o/$hex"
        private val single = total <= part
        private val capacity = if (single) total.toInt() else part
        private val sha = MessageDigest.getInstance("SHA-256")
        private val thumbSealed: ByteArray? = thumb?.let { sealThumb(it) }
        private val entry = entryOf(source, hex, thumbnail = thumb != null, sha256 = null)
        private val meta = mapOf(S3Client.TAG_HEADER to keys.tag(id, source.sizeBytes, source.modifiedMs))
        private var uploadId: String? = null
        private val etags = ArrayList<Pair<Int, String>>()

        /** The MD5 of each sealed part as it was sent, in order: the tag a bucket makes of them is compared with its own ([sealedTag]). */
        private val partMd5s = java.io.ByteArrayOutputStream()
        private var filled = 0
        private var closed = false

        /** This upload's own part buffer, taken at the first byte and given back when the file is done with ([release]). */
        private var held: ByteArray? = null
        private val buf: ByteArray get() = held ?: takePart(capacity).also { held = it }

        private fun release() {
            held?.let(::giveBack)
            held = null
        }

        private val sealing: SealingOutputStream

        init {
            val master = keys.master()
            sealing = try {
                SealingOutputStream.fresh(Sink(), master, CloudFormat.KIND_ORIGINAL, id, entry.blockJson(), source.sizeBytes)
            } catch (e: IllegalArgumentException) {
                // A start the format layer refuses (a size below zero, no random bytes) fails this file, never the whole run.
                throw IOException("the file could not be sealed", e)
            } catch (e: IllegalStateException) {
                throw IOException("the file could not be sealed", e)
            } finally {
                master.fill(0)
            }
        }

        private fun sealThumb(bytes: ByteArray): ByteArray {
            val master = keys.master()
            try {
                return CloudSeal.seal(master, CloudFormat.KIND_THUMB, id, bytes)
            } finally {
                master.fill(0)
            }
        }

        /** The ciphertext lands here: one part is held, and a full one goes out when more follows it. */
        private inner class Sink : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                var at = off
                var left = len
                while (left > 0) {
                    if (filled == capacity) {
                        if (single) throw IOException("the file is longer than it was said to be")
                        sendPart()
                    }
                    val n = minOf(left, capacity - filled)
                    System.arraycopy(b, at, buf, filled, n)
                    filled += n
                    at += n
                    left -= n
                }
            }
        }

        private fun sendPart() {
            val upload = uploadId ?: s3.createUpload(objectName, meta).also {
                uploadId = it
                state.add(objectName, it)
            }
            val number = etags.size + 1
            partMd5s.write(md5(buf, filled))
            etags += number to guarded { s3.uploadPart(objectName, upload, number, buf, filled, SigV4.sha256Hex(buf, 0, filled)) }
            filled = 0
        }

        override val output: OutputStream = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                sha.update(b, off, len)
                guarded { sealing.write(b, off, len) }
            }
        }

        /** The content size (what was written), after the last part is out; a single object waits for [commit]. */
        override fun finish(): Long {
            guarded {
                sealing.finishStream()
                if (!single && filled > 0) sendPart()
            }
            return sealing.plainBytes
        }

        override fun readBack(): InputStream? = null

        override val checkedByTarget: Boolean get() = true

        override fun commit(name: String, modifiedMs: Long) {
            guarded {
                // The order is the point: thumbnail, then the object, then its length, and only then the entry. A kill in between leaves an
                // object no entry names (found again from the object list and its metadata block), never an entry whose object is not there.
                // An id that was deleted gets its thumbnail written whatever the file gives (an empty one when it gives none), as a put back does: the purge
                // then sees something of the id newer than the tombstone's segment before the original is there.
                val anew = hex in again || deletedAt.containsKey(hex)
                (thumbSealed ?: if (anew) sealThumb(ByteArray(0)) else null)?.let { s3.put("t/$hex", it) }
                val upload = uploadId
                // The tag a bucket gives the sealed bytes when its tag is their MD5 (one write), or the MD5 of the parts' MD5s and their count.
                val sealedTag = if (upload == null) CloudKeys.hex(md5(buf, filled)) else CloudKeys.hex(md5(partMd5s.toByteArray())) + "-" + etags.size
                if (upload == null) {
                    s3.put(objectName, buf, filled, meta, SigV4.sha256Hex(buf, 0, filled))
                } else {
                    s3.complete(objectName, upload, etags)
                    state.remove(objectName, upload)
                }
                closed = true
                release()
                val head = s3.head(objectName)
                if (head == null || head.length != total) throw IOException("the stored object is not the length it should be")
                val sent = CloudKeys.hex(sha.digest())
                val at = entryTime(hex)
                if (anew) sentAnew += hex
                index.add(entry.copy(sha256 = sent, atMs = at))
                stored.remove(hex)
                if (byContent != null) uploaded.putIfAbsent(sent, hex to source.sizeBytes)
                lostIds.remove(hex)
                // An entry for an id with a tombstone goes at once, as a removal's segment does; any other at the next two hundred files.
                if (anew || index.pendingCount() >= flushEvery) flushQuietly()
                again.remove(hex)
                // Last, once nothing of the commit can fail any more, so a commit that ends part way leaves no record for a later row of
                // this id. Only a bucket whose own tag of the stored object is the checksum of the bytes sent vouches for them (any other
                // form keeps none), and the tag is kept as the bucket wrote it, so a later HEAD's answer is compared with the same text.
                val given = head.etag?.trim()?.trim('"')
                if (given != null && given.equals(sealedTag, ignoreCase = true)) stored[hex] = StoredCopy(sent, given)
            }
        }

        private fun md5(bytes: ByteArray, length: Int = bytes.size): ByteArray = MessageDigest.getInstance("MD5").apply { update(bytes, 0, length) }.digest()

        override fun discard() {
            // Whatever an earlier try of this file recorded is not this one's: a row written for it later keeps none.
            stored.remove(hex)
            val upload = uploadId
            if (upload != null && !closed) {
                try {
                    s3.abort(objectName, upload)
                    state.remove(objectName, upload)
                } catch (_: IOException) {
                    // It stays in the upload list: the next run's preflight aborts it.
                }
            }
            closed = true
            release()
            // The file's own key and the chunk that was held in memory are zeroed, and nothing more is sealed with them.
            sealing.close()
        }
    }

    /** A segment that cannot be stored now stays in the journal; only a bucket that cannot be used at all is passed on. */
    private fun flushQuietly() {
        try {
            flushLive()
        } catch (e: IOException) {
            val c = CloudErrors.classify(e)
            if (c is CloudFailure || c is java.io.InterruptedIOException) throw c
        }
    }

    override fun release() {
        keys.wipe()
        code.wipe()
        contents?.close()
        listSource?.close()
    }

    /** What is kept (and answered) is zero once the series is over ([BackupEndings.unreachableToKeep]): no retry follows it, and the next press is a new series. */
    override fun noteEnd(result: BackupResult): Int =
        state.setUnreachableRuns(BackupEndings.unreachableToKeep(result, BackupEndings.unreachableAfter(state.unreachableRuns(), result)))

    override fun finishRun() {
        // A run that ended before it looked (a stop, a hold) writes down what it started with: nothing changes.
        try {
            state.setLoss(lostIds, damagedSegments)
        } catch (_: IOException) {
            // Kept in memory for this run's words; the next check finds it again.
        }
        // A bucket that was refused, or never looked at in this run (nothing to copy and no check due), is left exactly as it was found: the
        // journal waits, and the next run's preflight (which looks first) stores it.
        if (repositoryRefused || !verified) return
        try {
            flushLive()
        } catch (_: IOException) {
            // Kept in the journal; the next run's preflight stores it.
        } catch (_: RuntimeException) {
        }
    }

    override fun listed(): Boolean = try {
        // The preflight looks at the repository first, then stores the journal: nothing is written into a bucket that was refused.
        if (index.pendingCount() > 0 && !repositoryRefused) preflight()
        index.pendingCount() == 0
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    /**
     * The first requests of a run (and the look at the bucket's records): whatever stops them for any reason other than a stop ends the run
     * as "cannot be used", since nothing else of the run can go on either. A stop is passed on.
     */
    private inline fun <T> startOfRun(block: () -> T): T = try {
        guarded(block)
    } catch (e: IOException) {
        if (e is CloudFailure || e is InterruptedIOException) throw e
        throw CloudUnavailable(CloudWhy.NO_CONNECTION, e)
    }

    /** Turns what the bucket or the network said into the engine's failure classes, and ends a run once three requests in a row have kept failing. */
    private inline fun <T> guarded(block: () -> T): T {
        try {
            return block()
        } catch (e: IOException) {
            val c = CloudErrors.classify(e)
            if (c !== e) throw c
            if (CloudErrors.isTransient(e) && s3.failedInARow >= BREAKER) throw CloudUnavailable(CloudWhy.NO_CONNECTION, e)
            throw e
        }
    }

    companion object {
        const val MIN_PART = 8 * 1024 * 1024

        /** Files a run uploads at once unless the destination says otherwise (13.11). */
        const val DEFAULT_UPLOADS = 3
        const val MAX_PARTS = 9000
        const val MAX_PART = 64 * 1024 * 1024
        private const val BREAKER = 3
        private const val FOREIGN_UPLOAD_AGE_MS = 24L * 60 * 60 * 1000

        /** Failed attempts to abort one of this phone's own stale uploads, over as many runs, before the id is let go. */
        private const val ABORT_TRIES = 5
        const val RECONCILE_EVERY_MS = 7L * 24 * 60 * 60 * 1000

        /** The biggest file whose possible copy with no hash is read back (256 MiB); a bigger one is uploaded as before. */
        const val READ_BACK_MAX = 256L * 1024 * 1024

        /** Objects of a file's size with no hash that are read back for it at most. */
        private const val READ_BACK_TRIES = 2

        /** Chunks (1 MiB each) asked for in one ranged read of a read-back: what it holds in memory at a time. */
        private const val READ_BACK_CHUNKS = 2
        private const val MAX_ADOPTED = 500

        /** `max(8 MiB, ceil(length / 9000))`: stays under every provider's 10,000-part limit. */
        fun partSize(objectLength: Long): Int {
            val need = (objectLength + MAX_PARTS - 1) / MAX_PARTS
            return if (need > MAX_PART) MAX_PART + 1 else maxOf(MIN_PART.toLong(), need).toInt()
        }
    }
}
