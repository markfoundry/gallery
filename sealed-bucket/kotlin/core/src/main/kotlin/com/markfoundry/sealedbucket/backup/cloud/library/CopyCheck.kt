package com.markfoundry.sealedbucket.backup.cloud.library

import com.markfoundry.sealedbucket.backup.cloud.CloudCryptoException
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.CloudFormat
import com.markfoundry.sealedbucket.backup.cloud.CloudIndex
import com.markfoundry.sealedbucket.backup.cloud.CloudKeys
import com.markfoundry.sealedbucket.backup.cloud.CloudRepo
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import com.markfoundry.sealedbucket.backup.cloud.CoreLog
import com.markfoundry.sealedbucket.backup.cloud.IndexView
import com.markfoundry.sealedbucket.backup.cloud.Repository
import com.markfoundry.sealedbucket.backup.cloud.S3Error
import com.markfoundry.sealedbucket.backup.cloud.S3Head
import com.markfoundry.sealedbucket.backup.cloud.Segment2
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope

/** What [CopyCheck.verify] found for one object. Only [Whole] can let a photo leave the phone, and only when its size and hash are the original's. */
sealed interface BucketCopy {
    /**
     * A live entry of the object with this size and hash, not rebuilt; the object's head read now (206, the exact length, a block of this key and
     * this id) and its content read back now ([CopyCheck.readBackOf]: whole, or its first and last chunk). [sha256] is the hash of the bytes read
     * back (lower-case) when it was read whole, else the entry's.
     */
    data class Whole(val size: Long, val sha256: String) : BucketCopy

    /** No live entry names the object, the object is not there (404), or the last backup check found it missing. */
    data object Missing : BucketCopy

    /** The entry says another size than the phone's file. */
    data class OtherSize(val size: Long) : BucketCopy

    /**
     * The object is not this file's: another length than the size makes, a block that does not open under this key, one of another id or size,
     * or content read back that does not open or whose bytes are not the entry's.
     */
    data object NotSame : BucketCopy

    /** The entry has no checksum: made again from the object's own block after a lost ledger, or written without one. */
    data object NoHash : BucketCopy

    /** Not known: the network, a bucket that answers a range with something else, a closed check. */
    data object NotChecked : BucketCopy
}

/** What [CopyCheck.look] found for one object right before or after a move. Only [THERE] lets it go on. */
enum class BucketLook { THERE, MISSING, OTHER_SIZE, NOT_CHECKED }

/**
 * How much of an object [CopyCheck.verify] reads back (docs/CLOUD_DELETE.md 12.1, guard 5): an object of up to [wholeUpTo] content bytes is read
 * whole, every chunk opened, and its bytes' SHA-256 must be the entry's; a bigger one (a video, mostly: the rule is by content size, so a big RAW
 * or panorama too) is spot-checked, its first and last chunk opened
 * (the last carries the last counter and the last flag: the object is whole, of one write, under this key), unless [inFull].
 */
data class CopyReadBack(val wholeUpTo: Long = WHOLE_UP_TO, val inFull: Boolean = false) {
    /** An object of [size] content bytes is spot-checked (its first and last chunk), not read whole. */
    fun spotChecks(size: Long): Boolean = !inFull && size > wholeUpTo

    /** The bytes [CopyCheck.verify] downloads for an object of [size] content bytes: all of it, or its head, first chunk and last chunk. */
    fun bytesFor(size: Long): Long {
        val kind = CloudFormat.KIND_ORIGINAL
        val length = CloudFormat.objectLength(kind, size)
        if (!spotChecks(size)) return length
        val n = CloudFormat.chunkCount(size, CloudChunks.CHUNK)
        return CloudChunks.HEAD + (CloudFormat.chunkStart(kind, 1) - CloudFormat.chunkStart(kind, 0)) + (length - CloudFormat.chunkStart(kind, n - 1))
    }

    companion object {
        /** 32 MiB: every photo is read whole. */
        const val WHOLE_UP_TO: Long = 32L shl 20
    }
}

/**
 * What [CopyCheck.verify] read back of an object it answered [BucketCopy.Whole] for ([CopyCheck.readBackOf]). [whole]: every chunk read and
 * the SHA-256 of all its plain bytes is the entry's; false: spot-checked, only [parts] were read (their plain bytes compared with nothing
 * here: the caller compares them with its own file at the same offsets). [tag]: the provider's `ETag` every answer gave, unquoted, or null.
 */
class ReadBackSeen internal constructor(val whole: Boolean, val tag: String?, val parts: List<ReadPart>)

/** [length] content bytes from [offset] (a chunk), read back and opened, and the SHA-256 of their plain bytes (lower-case hex). */
class ReadPart internal constructor(val offset: Long, val length: Int, val sha256: String)

/** Why a [CopyCheck] could not be made. */
enum class CopyCheckWhy {
    /** No network now. */
    OFFLINE,

    /** On mobile data: Free up space for the bucket uses an unmetered network only. */
    METERED,

    /** The bucket or the consent refuses (the [CloudWhy] beside it: the key, consent off, a newer format, a different backup ...). */
    REFUSED,

    /** The bucket did not answer after the client's tries. */
    UNREACHABLE,

    /** `repo.json` or the key object `k` is missing or damaged: the backup is not proved to be this phone's, so nothing is freed until a backup repairs it. */
    REPOSITORY_DAMAGED,

    /** The index has an unreadable segment, a gap, a bad line or a line of a newer format (a deletion, say), or its listing could not be read to the end. */
    LIST_DAMAGED,

    /** The check was closed (its scope ended). */
    CLOSED,
}

/** The counts of one read of the index (for the log): never a name. */
internal class CopyCheckStats(val segments: Int, val unreadable: Int, val gaps: Int, val badLines: Int, val newerLines: Int, val cut: Boolean, val strays: Int, val duplicateSeqs: Int) {
    /** Damage, or a line this reader cannot read: the check must not free anything against it (docs/CLOUD_DELETE.md section 3.5). */
    val damaged: Boolean get() = unreadable > 0 || gaps > 0 || badLines > 0 || newerLines > 0 || cut
}

/**
 * Free up space for the bucket (docs/CLOUD_DELETE.md sections 11 and 12.1): one read-only session that proves, object by object, that a whole copy of a
 * file is in the bucket. **It never writes, hides or deletes anything**: it holds only the read-only half of a session ([CloudReader]).
 *
 * Made by [CopyCheck.of]: the marker accepted (version 1, strict), the key object there and opening to this phone's key, then **the index read
 * whole from the bucket** (every segment fetched now, never the saved list) with no unreadable segment, gap, bad line or newer line. [verify] answers
 * [BucketCopy.Whole] only for a live entry with a hash and the file's size whose object was read back now (its first 2,088 bytes, then its
 * content: whole up to [CopyReadBack.wholeUpTo], else its first and last chunk, [readBackOf]). [look] is the last look
 * before a move and the look after it: the segments new since the last read, and a `HEAD` of every object with its exact length and, when the
 * provider gives one, the `ETag` the read-back was answered with ([tagOf]).
 *
 * [wanted]: the object paths (`o/<id>`) the caller will ask about; only their entries are kept (every segment is still read and counted). Null keeps all.
 */
class CopyCheck internal constructor(
    private val reader: CloudReader,
    private val wanted: Set<String>?,
    private val log: CoreLog = CoreLog.None,
    private val readBack: CopyReadBack = CopyReadBack(),
) {
    sealed interface Open {
        class Ready(val check: CopyCheck) : Open

        /** [refused] is the bucket's own reason when [why] is [CopyCheckWhy.REFUSED]. */
        class Cannot(val why: CopyCheckWhy, val refused: CloudWhy? = null) : Open
    }

    /** The ledger id of the destination this check reads. */
    val targetId: String get() = reader.targetId

    /** The stamp of this phone's records of the destination (another key or place: another stamp). */
    val stamp: String get() = reader.stamp

    /** What the first read of the index counted. */
    internal lateinit var stats: CopyCheckStats
        private set

    /** The segments read so far, name to listed size: a look reads only names not among them. */
    private val seen = HashMap<String, Long>()

    /** The numbers of the segments read, and the numbers they replace. */
    private val seqs = ArrayList<Int>()
    private val replaced = HashSet<Int>()

    /** The entries of the wanted ids, by id, in listing order, from every segment read so far. */
    private val lines = HashMap<String, MutableList<CloudEntry>>()

    /**
     * The latest tombstone time of each wanted id, from every segment read so far (spec/CLOUD_DELETE.md section 3.3): an id whose tombstone is later
     * than every one of its entries was deleted from the backup, and nothing here vouches for a copy of it.
     */
    private val tombstones = HashMap<String, Long>()

    /** Object path to what [verify] read back of it, for each it answered [BucketCopy.Whole] for. */
    private val readBacks = ConcurrentHashMap<String, ReadBackSeen>()

    /** A damage seen by a later read, or a read of the list that failed: every answer after it is "not checked". */
    @Volatile private var spoiled = false

    /** [sent]: a request went out and failed (what the bucket held then is not known); false when the gate refused before any. */
    private class Fault(val why: CopyCheckWhy, val refused: CloudWhy? = null, val sent: Boolean = true) : Exception(null, null, false, false)

    /** The marker, the key object, then the whole index. Null when it is fit for checking, else why not. Blocking. */
    internal fun open(): Open.Cannot? = try {
        gate()
        repository()
        val read = readIndex(first = true)
        stats = read
        log.i(TAG, "open: ${read.segments} segments, unreadable ${read.unreadable}, gaps ${read.gaps}, bad lines ${read.badLines}, newer ${read.newerLines}, cut ${read.cut}, strays ${read.strays}")
        if (read.damaged) Open.Cannot(CopyCheckWhy.LIST_DAMAGED) else null
    } catch (f: Fault) {
        log.i(TAG, "open: ${f.why}")
        Open.Cannot(f.why, f.refused)
    }

    /** The marker and the key object only, the refusals asked before a check starts: null when they are this phone's backup. Blocking. */
    internal fun probe(): Open.Cannot? = try {
        gate()
        repository()
        null
    } catch (f: Fault) {
        log.i(TAG, "probe: ${f.why}")
        Open.Cannot(f.why, f.refused)
    }

    private fun gate() {
        when (reader.gate(allowMetered = false)) {
            null -> Unit
            OpenWhy.OFFLINE -> throw Fault(CopyCheckWhy.OFFLINE, sent = false)
            OpenWhy.NEEDS_METERED -> throw Fault(CopyCheckWhy.METERED, sent = false)
            else -> throw Fault(CopyCheckWhy.CLOSED, sent = false)
        }
    }

    /** What a failed request means here. */
    private fun fault(e: IOException): Fault {
        val (why, refused) = CloudReader.reasonOf(e, reader.closed)
        return when (why) {
            OpenWhy.CLOSED -> Fault(CopyCheckWhy.CLOSED)
            OpenWhy.REFUSED -> Fault(CopyCheckWhy.REFUSED, refused)
            else -> Fault(CopyCheckWhy.UNREACHABLE)
        }
    }

    /** Guard 4's repository half: `repo.json` strict and of version 1, then `k` there and opening to this phone's key ([CloudReader.check]). */
    private fun repository() {
        val marker = try {
            reader.reads.marker()
        } catch (e: IOException) {
            throw fault(e)
        }
        if (marker != null && CloudRepo.isNewer(marker)) throw Fault(CopyCheckWhy.REFUSED, CloudWhy.NEWER_FORMAT)
        // A missing or damaged marker is repaired by the next backup run; until then the bucket is not proved to be a backup of this version.
        if (marker == null || CloudRepo.parseRepo(marker)?.accepted != true) throw Fault(CopyCheckWhy.REPOSITORY_DAMAGED)
        when (val c = reader.check()) {
            is CloudReader.RepoCheck.Ok -> if (c.keyObjectMissing) throw Fault(CopyCheckWhy.REPOSITORY_DAMAGED)
            is CloudReader.RepoCheck.Refused -> throw Fault(CopyCheckWhy.REFUSED, c.why)
            CloudReader.RepoCheck.Unreachable -> throw Fault(CopyCheckWhy.UNREACHABLE)
            CloudReader.RepoCheck.Closed -> throw Fault(CopyCheckWhy.CLOSED)
        }
    }

    /**
     * The listing of `x/`, then every segment not read yet, fetched from the bucket now: opened, parsed, counted. With [first] every segment is new.
     * A segment read before and listed no more, or listed with another size, is damage. Throws [Fault] for a request that failed, and then keeps
     * nothing of this read: a segment is taken as read only once every new one was fetched and their entries merged, so the next read asks again.
     */
    private fun readIndex(first: Boolean): CopyCheckStats {
        val names = ArrayList<Pair<String, Long>>()
        var strays = 0
        var cut = false
        try {
            var token: String? = null
            val tokens = HashSet<String>()
            var pages = 0
            var listed = 0
            listing@ do {
                gate()
                val page = reader.reads.list(X, LIST_PAGE, token)
                if (page.objects.size > LIST_PAGE || page.unfinished) cut = true
                for (k in 0 until minOf(page.objects.size, LIST_PAGE)) {
                    val o = page.objects[k]
                    val name = o.key.removePrefix(X)
                    when {
                        CloudIndex.segmentId(name) == null -> strays++
                        names.size < LibraryIndex.MAX_SEGMENTS -> names += name to o.size
                        else -> {
                            cut = true
                            break@listing
                        }
                    }
                }
                listed += minOf(page.objects.size, LIST_PAGE)
                token = page.next
                if (token != null && (token.length > LibraryIndex.MAX_TOKEN || ++pages >= LibraryIndex.MAX_LIST_PAGES || listed >= LibraryIndex.MAX_LISTED || !tokens.add(token))) {
                    cut = true
                    token = null
                }
            } while (token != null)
        } catch (e: IOException) {
            throw fault(e)
        }
        val listedNow = names.toMap()
        // A segment read before that is gone or of another size now: what it held cannot be told any more.
        var unreadable = seen.count { (name, size) -> listedNow[name] != size }
        var badLines = 0
        var newer = 0
        val fresh = names.distinctBy { it.first }.filter { (name, size) -> first || seen[name] != size }
        val readNow = ArrayList<Segment2>()
        for ((name, size) in fresh) {
            gate()
            val seg = segment(name, size)
            if (seg == null) {
                unreadable++
                continue
            }
            badLines += seg.malformed
            newer += seg.newer
            readNow += seg
        }
        for (seg in readNow) {
            seqs += seg.seq
            for (n in seg.replaces) if (n != seg.seq) replaced += n
        }
        for (seg in readNow) {
            // A segment another one replaces is not read for its entries or its tombstones (no compaction writes one yet).
            if (seg.seq in replaced) continue
            for (e in seg.entries) if (wanted == null || (OBJECT + e.id) in wanted) lines.getOrPut(e.id) { ArrayList(1) } += e
            for (t in seg.tombstones) if (wanted == null || (OBJECT + t.id) in wanted) tombstones.merge(t.id, t.atMs, ::maxOf)
        }
        // Only now, with all of them in: a read cut short by a failure (above) marked none, so none is skipped next time.
        for ((name, size) in fresh) seen[name] = size
        val max = seqs.maxOrNull() ?: 0
        val numbers = HashSet<Int>(seqs).also { it += replaced }
        val gaps = max - numbers.count { it in 1..max }
        return CopyCheckStats(names.size + strays, unreadable, gaps, badLines, newer, cut, strays, seqs.size - seqs.toSet().size)
    }

    /** One segment fetched now and opened: null when it is not there, not ours or does not open (unreadable). */
    private fun segment(name: String, size: Long): Segment2? {
        if (size > SegmentCache.MAX_SEGMENT || CloudFormat.plainLength(CloudFormat.KIND_INDEX, size) < 0) return null
        val sealed = try {
            reader.reads.get(X + name, limit = SegmentCache.MAX_SEGMENT)
        } catch (e: IOException) {
            if (e is S3Error && e.code == TOO_LARGE && !reader.closed) return null
            throw fault(e)
        } ?: return null
        val id = CloudIndex.segmentId(name) ?: return null
        val plain = try {
            reader.openSmall(CloudFormat.KIND_INDEX, id, sealed)
        } catch (_: CloudCryptoException) {
            return null
        } catch (_: InterruptedIOException) {
            throw Fault(CopyCheckWhy.CLOSED)
        }
        // By the format 2 rules: a tombstone is read (it is neither damage nor a line this reader skips), and a line it cannot read is counted.
        return IndexView.parseSegment(plain)
    }

    /**
     * The entry of [id] as version 1 merges it from every segment read so far, or null: when no entry names it, and when a tombstone later than every
     * one of its entries decides it (deleted from the backup; a tie goes to the entry). A deleted id has no entry here, so no copy of it is ever "whole".
     */
    private fun entryOf(id: String): CloudEntry? {
        val same = lines[id] ?: return null
        val deletedAt = tombstones[id]
        if (deletedAt != null && deletedAt > same.maxOf { it.atMs }) return null
        return CloudEntry.merge(same).firstOrNull()
    }

    /** The id of an object path `o/<64 lower-case hex>`, or null. */
    private fun idOf(objectPath: String): String? =
        objectPath.removePrefix(OBJECT).takeIf { objectPath.startsWith(OBJECT) && it.length == 2 * CloudFormat.ID_BYTES && CloudKeys.fromHex(it) != null && it == it.lowercase() }

    /**
     * The copy at [objectPath] (`o/<id>`) of a file of [size] bytes: [BucketCopy.Whole] with the entry's hash only when guards 3, 5 and 6 hold. Any doubt is
     * another answer and keeps the photo. [stop] is asked before each window of the read-back: true ends it there, [BucketCopy.NotChecked]. Every
     * answer of the read-back must carry the same `ETag` (or none): another one partway is an object written again while it was read, not checked.
     * That `ETag` is [tagOf] after a [BucketCopy.Whole]. Blocking.
     */
    fun verify(objectPath: String, size: Long, stop: () -> Boolean = { false }): BucketCopy {
        readBacks.remove(objectPath)
        val id = idOf(objectPath) ?: return BucketCopy.Missing
        if (spoiled || reader.closed) return BucketCopy.NotChecked
        if (wanted != null && objectPath !in wanted) return BucketCopy.NotChecked
        if (id in reader.lostIds) return BucketCopy.Missing
        val entry = entryOf(id) ?: return BucketCopy.Missing
        if (entry.size != size) return BucketCopy.OtherSize(entry.size)
        val hash = entry.sha256
        if (entry.rebuilt || hash == null) return BucketCopy.NoHash
        if (reader.gate(allowMetered = false) != null) return BucketCopy.NotChecked
        val answered = HashSet<String?>()
        val fetch = RangeFetch { from, to -> reader.reads.getRanged(objectPath, from, to).also { answered += etagOf(it.etag) } }
        return try {
            // Read now, never the phone's kept head: the store is not given.
            val obj = CloudChunks.head(reader, id, size, fetch, store = null)
            // The bytes read must be the entry's: the caller compares that hash with the file's own, read fresh on the phone.
            val parts = ArrayList<ReadPart>()
            val read = contentHash(obj, fetch, stop, parts)
            when {
                // Another ETag partway: what was read is not known to be one object.
                answered.size > 1 -> BucketCopy.NotChecked
                read != null && !read.equals(hash, ignoreCase = true) -> BucketCopy.NotSame
                else -> {
                    readBacks[objectPath] = ReadBackSeen(whole = read != null, tag = answered.singleOrNull(), parts = if (read != null) emptyList() else parts)
                    BucketCopy.Whole(entry.size, read ?: hash)
                }
            }
        } catch (e: ChunkRefused) {
            if (e.why == OpenWhy.DAMAGED) BucketCopy.NotSame else BucketCopy.NotChecked
        } catch (e: S3Error) {
            if (e.status == 404) BucketCopy.Missing else BucketCopy.NotChecked
        } catch (e: IOException) {
            BucketCopy.NotChecked
        }
    }

    /**
     * Guard 5's read-back of [obj], every byte from the bucket now (no store): read whole up to [CopyReadBack.wholeUpTo] (or [CopyReadBack.inFull]),
     * every chunk opened with its own counter and tag, and the SHA-256 of the plain bytes is returned (lower-case hex); a bigger object is
     * spot-checked, its first and last chunk opened and their plain bytes' hashes added to [parts], and null is returned (nothing of the whole
     * was hashed). Off an unmetered network, a chunk that does not open, or an answer that cannot be used throws [ChunkRefused]; a failed
     * request throws as it failed.
     */
    private fun contentHash(obj: ChunkedObject, fetch: RangeFetch, stop: () -> Boolean, parts: MutableList<ReadPart>): String? {
        val n = obj.chunkCount
        if (!readBack.spotChecks(obj.size)) {
            val digest = MessageDigest.getInstance("SHA-256")
            var first = 0L
            while (first < n) {
                goOn(stop)
                CloudChunks.window(reader, obj, first, CloudChunks.PHOTO_WINDOW, fetch) { _, plain, length -> digest.update(plain, 0, length) }
                first += CloudChunks.PHOTO_WINDOW
            }
            return hex(digest.digest())
        }
        for (i in listOf(0L, n - 1)) {
            goOn(stop)
            CloudChunks.window(reader, obj, i, 1, fetch) { index, plain, length ->
                val one = MessageDigest.getInstance("SHA-256").apply { update(plain, 0, length) }.digest()
                parts += ReadPart(index * CloudChunks.CHUNK, length, hex(one))
            }
        }
        return null
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /**
     * The provider's `ETag` of the bytes the last [verify] of [objectPath] read back, when it said [BucketCopy.Whole] and every answer gave the
     * same one; null when the provider gave none. A caller that keeps it passes it to a later check's [look] and [lookAfter].
     */
    fun tagOf(objectPath: String): String? = readBacks[objectPath]?.tag

    /** What the last [verify] of [objectPath] read back, when it answered [BucketCopy.Whole]: read whole or spot-checked, and the parts. */
    fun readBackOf(objectPath: String): ReadBackSeen? = readBacks[objectPath]

    /** Before each window of a read-back: not stopped, and still on an unmetered network. */
    private fun goOn(stop: () -> Boolean) {
        if (stop()) throw ChunkRefused(OpenWhy.CLOSED, "stopped")
        if (reader.gate(allowMetered = false) != null) throw ChunkRefused(OpenWhy.OFFLINE, "not on an unmetered network")
    }

    /**
     * The last look before a move, and the look after it (guard 6): the segments new since the last read (any damage or newer line in them, a segment
     * gone, or a request for the list that failed makes every answer [BucketLook.NOT_CHECKED], and so does every later answer of this check), each object's entry still live with [expected]'s
     * size and hash, and a `HEAD` of it with exactly the length that size makes and the `ETag` the read-back was answered with ([sameWrite]).
     * [expected]: object path to the size and hash the check verified; [tags]: object path to the `ETag` its read-back gave ([tagOf]), kept by
     * the caller across checks (this check's own when not given). Blocking.
     *
     * [strict]: the look that stands in for a read-back (Free up space's Quick check). An object then counts only with a tag given for it
     * in [tags], of the form a write's checksum has (32 hex characters, or those, a dash and a count of parts), the very same one on the
     * `HEAD`, not a weak one (`W/`), and in the provider's standard storage class ([S3Head.standard]: an object a lifecycle rule moved to
     * an archive keeps its length and tag while a read of it fails). Anything else is [BucketLook.NOT_CHECKED], never there.
     */
    fun look(expected: Map<String, BucketCopy.Whole>, tags: Map<String, String> = emptyMap(), strict: Boolean = false): Map<String, BucketLook> {
        val none = expected.mapValues { BucketLook.NOT_CHECKED }
        if (spoiled || reader.closed) return none
        val again = try {
            gate()
            readIndex(first = false)
        } catch (f: Fault) {
            // A request of the list that failed: what the bucket held then is not known, so nothing later vouches for a copy. A gate that
            // refused sent nothing, and the next read asks for every new segment again.
            if (f.sent) spoiled = true
            log.i(TAG, "look: ${f.why}, spoiled $spoiled")
            return none
        }
        if (again.damaged) {
            spoiled = true
            log.i(TAG, "look: the list changed, unreadable ${again.unreadable}, gaps ${again.gaps}, bad lines ${again.badLines}, newer ${again.newerLines}")
            return none
        }
        val out = HashMap<String, BucketLook>()
        for ((path, want) in expected) {
            out[path] = lookAt(path, want, tags, strict)
        }
        return out
    }

    private fun lookAt(path: String, want: BucketCopy.Whole, tags: Map<String, String>, strict: Boolean): BucketLook {
        val id = idOf(path) ?: return BucketLook.MISSING
        if (wanted != null && path !in wanted) return BucketLook.NOT_CHECKED
        if (id in reader.lostIds) return BucketLook.MISSING
        val entry = entryOf(id) ?: return BucketLook.MISSING
        if (entry.size != want.size || entry.rebuilt || entry.sha256 != want.sha256) return BucketLook.OTHER_SIZE
        if (reader.gate(allowMetered = false) != null) return BucketLook.NOT_CHECKED
        val head = try {
            reader.reads.head(path)
        } catch (e: IOException) {
            return BucketLook.NOT_CHECKED
        } ?: return BucketLook.MISSING
        if (head.length < 0) return BucketLook.NOT_CHECKED
        if (head.length != CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, want.size)) return BucketLook.OTHER_SIZE
        return if (strict) sameWriteStrict(path, head, tags) else sameWrite(path, head, tags)
    }

    /**
     * [sameWrite] for a look that stands in for a read-back: no tag kept, a tag of another form, a weak tag or none on the `HEAD`, or an
     * object outside the standard storage class is [BucketLook.NOT_CHECKED]; another strict tag is [BucketLook.OTHER_SIZE].
     */
    private fun sameWriteStrict(path: String, head: S3Head, tags: Map<String, String>): BucketLook {
        val kept = tags[path]?.takeIf(::isChecksumTag) ?: return BucketLook.NOT_CHECKED
        if (!head.standard) return BucketLook.NOT_CHECKED
        val raw = head.etag?.trim() ?: return BucketLook.NOT_CHECKED
        if (raw.startsWith("W/")) return BucketLook.NOT_CHECKED
        val now = raw.trim('"').takeIf(::isChecksumTag) ?: return BucketLook.NOT_CHECKED
        return if (now == kept) BucketLook.THERE else BucketLook.OTHER_SIZE
    }

    /**
     * The object a `HEAD` found, of the right length, against the `ETag` its read-back was answered with ([tags], else this check's own):
     * [BucketLook.THERE] when it is the same, or when none was kept (a provider that gives none: the length alone decides);
     * [BucketLook.OTHER_SIZE] when it is another one (the object was written again since: other bytes of the same length, maybe);
     * [BucketLook.NOT_CHECKED] when one was kept and the `HEAD` gave none.
     */
    private fun sameWrite(path: String, head: S3Head, tags: Map<String, String>): BucketLook {
        val kept = etagOf(tags[path]) ?: readBacks[path]?.tag ?: return BucketLook.THERE
        val now = etagOf(head.etag) ?: return BucketLook.NOT_CHECKED
        return if (now == kept) BucketLook.THERE else BucketLook.OTHER_SIZE
    }

    /**
     * The look after a move (guard 6), which is never silent: a `HEAD` of every object **whatever the state of the list**, because a definite
     * answer needs no list. No object is [BucketLook.MISSING], another length [BucketLook.OTHER_SIZE]. [BucketLook.THERE] only when the new
     * segments read whole too and the entry is still live with [expected]'s size and hash (as [look] has it). [BucketLook.NOT_CHECKED] only
     * when no `HEAD` could be made (the network, a closed check) or when the list cannot vouch for an object of the right length. The `ETag`
     * is compared as [look] does ([tags]): another one is [BucketLook.OTHER_SIZE] whatever the list. Blocking.
     */
    fun lookAfter(expected: Map<String, BucketCopy.Whole>, tags: Map<String, String> = emptyMap()): Map<String, BucketLook> {
        if (reader.closed) return expected.mapValues { BucketLook.NOT_CHECKED }
        val listed = !spoiled && try {
            gate()
            val again = readIndex(first = false)
            if (again.damaged) {
                spoiled = true
                log.i(TAG, "lookAfter: the list changed, unreadable ${again.unreadable}, gaps ${again.gaps}, bad lines ${again.badLines}, newer ${again.newerLines}")
            }
            !again.damaged
        } catch (f: Fault) {
            if (f.sent) spoiled = true
            log.i(TAG, "lookAfter: ${f.why}, spoiled $spoiled")
            false
        }
        val out = HashMap<String, BucketLook>()
        for ((path, want) in expected) out[path] = afterAt(path, want, listed, tags)
        return out
    }

    private fun afterAt(path: String, want: BucketCopy.Whole, listed: Boolean, tags: Map<String, String>): BucketLook {
        val id = idOf(path) ?: return BucketLook.MISSING
        if (reader.gate(allowMetered = false) != null) return BucketLook.NOT_CHECKED
        val head = try {
            reader.reads.head(path)
        } catch (e: IOException) {
            return BucketLook.NOT_CHECKED
        } ?: return BucketLook.MISSING
        if (head.length < 0) return BucketLook.NOT_CHECKED
        if (head.length != CloudFormat.objectLength(CloudFormat.KIND_ORIGINAL, want.size)) return BucketLook.OTHER_SIZE
        val write = sameWrite(path, head, tags)
        if (write != BucketLook.THERE) return write
        // The object is there with the right length: only a list read whole now says it is still this file's.
        if (!listed || (wanted != null && path !in wanted)) return BucketLook.NOT_CHECKED
        if (id in reader.lostIds) return BucketLook.MISSING
        val entry = entryOf(id) ?: return BucketLook.MISSING
        return if (entry.size != want.size || entry.rebuilt || entry.sha256 != want.sha256) BucketLook.OTHER_SIZE else BucketLook.THERE
    }

    /** Ends every request of this check at once and for good, and wipes its keys. */
    fun close() = reader.close()

    companion object {
        private const val TAG = "CopyCheck"
        private const val X = "x/"
        internal const val OBJECT = "o/"
        private const val LIST_PAGE = 1000
        private const val TOO_LARGE = "TooLarge"

        private val CHECKSUM_TAG = Regex("[0-9a-fA-F]{32}(-[1-9][0-9]{0,4})?")

        /** [tag] has the form of a write's checksum: the MD5 of one write (32 hex characters), or of its parts' MD5s with a dash and their count. */
        fun isChecksumTag(tag: String): Boolean = CHECKSUM_TAG.matches(tag)

        /** An `ETag` as compared here: without its quotes and a weak `W/`; null when there is none. */
        private fun etagOf(raw: String?): String? = raw?.trim()?.removePrefix("W/")?.trim('"')?.takeIf { it.isNotEmpty() }

        /**
         * A [CopyCheck] of [repository] now (docs/CLOUD_DELETE.md section 11), over a read-only session of it ([Repository.checkReader], which
         * has no way to write) that is **closed when [scope] ends** (or by [CopyCheck.close]). Unmetered only. Reads `repo.json`, `k` and every
         * index segment: blocking, off the main thread. [wanted]: the object paths the caller will ask about (null: all). [readBack]: how much of
         * each object [verify] reads back.
         */
        fun of(
            repository: Repository,
            scope: CoroutineScope,
            link: () -> Link,
            wanted: Collection<String>? = null,
            log: CoreLog = CoreLog.None,
            readBack: CopyReadBack = CopyReadBack(),
        ): Open =
            when (val made = repository.checkReader(scope, link)) {
                is Repository.CheckReader.Cannot -> Open.Cannot(CopyCheckWhy.REFUSED, made.why)
                is Repository.CheckReader.Ready -> {
                    val check = CopyCheck(made.reader, wanted?.toHashSet(), log, readBack)
                    val cannot = try {
                        check.open()
                    } catch (t: Throwable) {
                        check.close()
                        throw t
                    }
                    if (cannot == null) Open.Ready(check) else cannot.also { check.close() }
                }
            }

        /**
         * Why a [CopyCheck] of [repository] could not be made now, from `repo.json` and the key object alone (no index is read): what Free
         * up space asks before it starts. Null when they are this phone's backup and the network is unmetered. Blocking, off the main thread.
         */
        fun refusalOf(repository: Repository, scope: CoroutineScope, link: () -> Link, log: CoreLog = CoreLog.None): Open.Cannot? =
            when (val made = repository.checkReader(scope, link)) {
                is Repository.CheckReader.Cannot -> Open.Cannot(CopyCheckWhy.REFUSED, made.why)
                is Repository.CheckReader.Ready -> {
                    val check = CopyCheck(made.reader, emptySet(), log)
                    try {
                        check.probe()
                    } finally {
                        check.close()
                    }
                }
            }
    }
}
