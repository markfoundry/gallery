package com.markfoundry.gallery.freeup

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Job

/** A clock the tests move by hand; [pause] moves it as a wait would. */
class FakeClock(var t: Long = NOW) {
    fun now(): Long = t

    suspend fun pause(ms: Long) {
        t += ms
    }

    companion object {
        /** 27 Dec 2026, 12:00 UTC. */
        const val NOW = 1_798_372_800_000L
        const val DAY = 24L * 60 * 60 * 1000
    }
}

/**
 * The library for [LocalPort], with real bytes per item: rows with size, DATE_MODIFIED, GENERATION_MODIFIED, the Trash flag and
 * the volume, and hooks that change a file at a named moment. [canReadOriginals] false is location access off.
 */
class FakeLibrary(private val clock: FakeClock = FakeClock()) : LocalPort {
    class Entry(var row: LocalRow, var bytes: ByteArray, val item: MediaItem)

    val entries = LinkedHashMap<Long, Entry>()
    override var canReadOriginals = true

    /** MediaStore does not answer a row query. */
    var rowsFail = false

    /** Items whose bytes cannot be opened. */
    var unreadable = emptySet<Long>()

    /** Unknown 2: whether an item in Trash can be read as an original. */
    var trashReadable = true

    /** Trashing changes GENERATION_MODIFIED (MediaStore updates the row). */
    var trashBumpsGeneration = true

    /** Run once at the next open of the item: a write while it is being read. */
    val onOpen = HashMap<Long, () -> Unit>()

    /** Every open: id and whether it was asked for in Trash. */
    val opens = mutableListOf<Pair<Long, Boolean>>()

    /** A missing row means gone (full access, the volume mounted); false: the app may simply not see it. */
    var absenceTells = true

    override fun absenceIsGone(volume: String): Boolean = absenceTells

    fun add(
        id: Long,
        bytes: ByteArray = bytesOf(id),
        name: String = "IMG_$id.jpg",
        folder: String = "DCIM/Camera/",
        video: Boolean = false,
        takenMs: Long = clock.t - 400 * FakeClock.DAY,
        addedSec: Long = (clock.t - 300 * FakeClock.DAY) / 1000,
        modifiedSec: Long = (clock.t - 200 * FakeClock.DAY) / 1000,
        favorite: Boolean = false,
        volume: String = "external_primary",
    ): MediaItem {
        val item = MediaItem(
            id = id, isVideo = video, mime = if (video) "video/mp4" else "image/jpeg", name = name, takenMs = takenMs,
            dateSource = DateSource.TAKEN, sizeBytes = bytes.size.toLong(), width = 4, height = 3, durationMs = 0, bucket = "Camera",
            relativePath = folder, favorite = favorite, addedSec = addedSec, modifiedSec = modifiedSec,
        )
        entries[id] = Entry(LocalRow(id, bytes.size.toLong(), modifiedSec, 10 + id, trashed = false, expiresSec = 0, volume = volume), bytes, item)
        return item
    }

    fun item(id: Long): MediaItem = entries.getValue(id).item

    fun items(): List<MediaItem> = entries.values.filter { !it.row.trashed }.map { it.item }

    /** Another app writes the file: new bytes, a new generation; [sameSecond] keeps DATE_MODIFIED and [sameSize] the length. */
    fun edit(id: Long, flipAt: Int = 3, sameSecond: Boolean = true) {
        val e = entries.getValue(id)
        val b = e.bytes.copyOf()
        b[flipAt] = (b[flipAt].toInt() xor 0x5a).toByte()
        e.bytes = b
        e.row = e.row.copy(generation = e.row.generation + 1, modifiedSec = if (sameSecond) e.row.modifiedSec else e.row.modifiedSec + 7)
    }

    /** An edit nothing in the row shows (a write MediaStore did not see): only the bytes tell. */
    fun editSilently(id: Long, flipAt: Int = 3) {
        val e = entries.getValue(id)
        val b = e.bytes.copyOf()
        b[flipAt] = (b[flipAt].toInt() xor 0x5a).toByte()
        e.bytes = b
    }

    /** A change to the row only (a favourite, a tag): a new generation, the bytes as they are. */
    fun touch(id: Long) {
        val e = entries.getValue(id)
        e.row = e.row.copy(generation = e.row.generation + 1)
    }

    fun trash(id: Long) {
        val e = entries[id] ?: return
        if (e.row.trashed) return
        e.row = e.row.copy(trashed = true, expiresSec = clock.t / 1000 + 30 * 24 * 3600, generation = e.row.generation + if (trashBumpsGeneration) 1 else 0)
    }

    fun restore(id: Long) {
        val e = entries[id] ?: return
        if (!e.row.trashed) return
        e.row = e.row.copy(trashed = false, expiresSec = 0, generation = e.row.generation + if (trashBumpsGeneration) 1 else 0)
    }

    fun delete(id: Long) {
        entries.remove(id)
    }

    fun trashed(id: Long): Boolean? = entries[id]?.row?.trashed

    fun bytes(id: Long): ByteArray = entries.getValue(id).bytes

    /** Rows MediaStore gives with no size, as the phone's port sees them: [row] cannot read one, [rows] leaves it out. */
    val sizeless = mutableSetOf<Long>()

    /** Runs once, at the next row read: an answer to a request that lands while its caller looks at the library. */
    var onNextRead: (() -> Unit)? = null

    override fun row(ref: LocalRef): LocalRow? {
        onNextRead?.let {
            onNextRead = null
            it()
        }
        if (rowsFail) throw IOException("MediaStore did not answer")
        if (ref.id in sizeless) throw IOException("MediaStore gave no size")
        return entries[ref.id]?.row
    }

    /** The ids each [rows] query asked for, in order. */
    val rowsAsked = mutableListOf<List<Long>>()

    override fun rows(refs: List<LocalRef>): Map<Long, LocalRow?> {
        rowsAsked += refs.map { it.id }
        return super.rows(refs.filter { it.id !in sizeless })
    }

    /** Takes [id] out of Trash and trashes it again [laterMs] later: a new DATE_EXPIRES, the bytes as they are. */
    fun trashAgain(id: Long, laterMs: Long = 60_000) {
        restore(id)
        clock.t += laterMs
        trash(id)
    }

    override fun openOriginal(ref: LocalRef, trashed: Boolean): InputStream {
        opens += ref.id to trashed
        if (!canReadOriginals) throw LocationAccessLost()
        val e = entries[ref.id] ?: throw FileNotFoundException("no row")
        if (e.row.trashed != trashed) throw FileNotFoundException("not there")
        if (trashed && !trashReadable) throw SecurityException("not readable in Trash")
        if (ref.id in unreadable) throw IOException("cannot read")
        val bytes = e.bytes
        val hook = onOpen.remove(ref.id)
        return object : FilterInputStream(ByteArrayInputStream(bytes)) {
            private var fired = false

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!fired && hook != null) {
                    fired = true
                    hook()
                }
                return super.read(b, off, len)
            }
        }
    }

    companion object {
        fun bytesOf(id: Long, size: Int = 3000): ByteArray = ByteArray(size) { ((it * 31) + id.toInt() * 7).toByte() }
    }
}

/**
 * The screen's Trash and Restore requests over a [FakeLibrary]: each answer is ALLOW (it moves, the dialog counts as answered),
 * DENY (answered, nothing moves), NOTHING (no answer, the dialog stays up), UNASKED (no dialog could open), LIE_ALLOW (answered
 * yes but nothing moved) or MOVES_SILENTLY (moved, no answer seen). [onAsk] runs while the dialog is up, before it lands.
 *
 * As on the phone, the request is out when the returned job ends and the answer comes after: it lands at the caller's next look
 * at the library ([FakeLibrary.onNextRead]), never before the caller took its count. A dialog that could not open counts at once,
 * inside the request, as MediaActions counts it. [otherAnswerWhileSent] is another dialog of the process answered while this
 * request waited to go out (behind another action).
 */
class FakeRequests(private val lib: FakeLibrary) : TrashRequests {
    enum class Answer { ALLOW, DENY, NOTHING, UNASKED, LIE_ALLOW, MOVES_SILENTLY }

    var trashAnswers = ArrayDeque<Answer>()
    var restoreAnswers = ArrayDeque<Answer>()
    var defaultAnswer = Answer.ALLOW
    val trashCalls = mutableListOf<List<Long>>()
    val restoreCalls = mutableListOf<List<Long>>()
    var onAsk: ((List<Long>) -> Unit)? = null

    /** Runs when a Restore request is made, before it lands. */
    var onRestore: ((List<Long>) -> Unit)? = null
    override var answered = 0
    override var unasked = 0
    var otherAnswerWhileSent = false

    private fun done(): Job = Job().apply { complete() }

    override fun trash(items: List<MediaItem>): Job? {
        val ids = items.map { it.id }
        trashCalls += ids
        onAsk?.invoke(ids)
        answer(trashAnswers.removeFirstOrNull() ?: defaultAnswer, ids, lib::trash)
        return done()
    }

    override fun restore(items: List<MediaItem>): Job? {
        val ids = items.map { it.id }
        restoreCalls += ids
        onRestore?.invoke(ids)
        answer(restoreAnswers.removeFirstOrNull() ?: Answer.ALLOW, ids, lib::restore)
        return done()
    }

    private fun answer(a: Answer, ids: List<Long>, apply: (Long) -> Unit) {
        if (otherAnswerWhileSent) answered++
        if (a == Answer.UNASKED) {
            unasked++
            return
        }
        val before = lib.onNextRead
        lib.onNextRead = {
            before?.invoke()
            land(a, ids, apply)
        }
    }

    private fun land(a: Answer, ids: List<Long>, apply: (Long) -> Unit) {
        when (a) {
            Answer.ALLOW -> {
                ids.forEach(apply)
                answered++
            }
            Answer.DENY, Answer.LIE_ALLOW -> answered++
            Answer.NOTHING, Answer.UNASKED -> Unit
            Answer.MOVES_SILENTLY -> ids.forEach(apply)
        }
    }
}

/**
 * A copy reader over a map of paths to bytes (the drive), with the drive's failures: [gone] (unplugged), [listingFails],
 * [noSizes] (a provider that gives none), [goneAfterReads] (pulled after that many reads). Counts every read.
 */
class FakeCopies(override val destination: FreeUpDestination = DEST) : CopyReader {
    val files = HashMap<String, ByteArray>()
    val dirs = HashSet<String>()
    var gone = false
    var listingFails = false
    var noSizes = false
    var goneAfterReads: Int? = null

    /** How far every read says it went, and the parts it gives (a drive's is whole: these are a reader that says otherwise). */
    var level = ReadLevel.WHOLE
    var parts = emptyList<CopyPart>()
    val reads = mutableListOf<String>()

    override fun prepare() {
        if (gone) throw com.markfoundry.sealedbucket.backup.TargetUnavailable("gone")
    }

    override fun read(destPath: String, expectedSize: Long, stop: () -> Boolean): CopyRead {
        if (gone) throw com.markfoundry.sealedbucket.backup.TargetUnavailable("gone")
        goneAfterReads?.let { if (reads.size >= it) { gone = true; throw com.markfoundry.sealedbucket.backup.TargetUnavailable("pulled") } }
        reads += destPath
        if (listingFails) return CopyRead.NotChecked
        if (destPath in dirs) return CopyRead.Missing
        val b = files[destPath] ?: return CopyRead.Missing
        if (!noSizes && b.size.toLong() != expectedSize) return CopyRead.OtherSize(b.size.toLong())
        if (stop()) return CopyRead.Stopped
        return CopyRead.Read(Fingerprint.of(ByteArrayInputStream(b)), destPath.substringAfterLast('/'), level = level, parts = parts)
    }

    override fun look(copies: Map<String, Long>): Map<String, CopyLook> {
        if (gone) throw com.markfoundry.sealedbucket.backup.TargetUnavailable("gone")
        return copies.mapValues { (p, size) ->
            when {
                listingFails -> CopyLook.NOT_CHECKED
                p in dirs -> CopyLook.MISSING
                files[p] == null -> CopyLook.MISSING
                noSizes -> CopyLook.NOT_CHECKED
                files.getValue(p).size.toLong() != size -> CopyLook.OTHER_SIZE
                else -> CopyLook.THERE
            }
        }
    }

    companion object {
        const val TREE = "content://com.android.externalstorage.documents/tree/1234-ABCD%3A"
        val DEST = FreeUpRules.destinationOf(BackupConfig(treeUri = TREE, destName = "Stick")).first!!
    }
}

/**
 * A bucket session over a map of object paths (`o/<id>`) to the bytes the bucket's entry was made of ([BucketSession]): [verify]
 * answers [BucketRead.Whole] with their size and hash, or what [answers] says for a path; [lookAnswers] the same for [look].
 * [etags]: the provider's tag of each object now (none: it gives none); a look given another tag for a path finds another copy.
 * [metered] is the phone off an unmetered network. Counts every verify and look; never writes anything anywhere.
 */
class FakeBucketSession : BucketSession {
    val copies = HashMap<String, ByteArray>()
    val answers = HashMap<String, BucketRead>()
    val lookAnswers = HashMap<String, CopyLook>()
    var metered = false
    var meteredAfterVerifies: Int? = null
    var closed = false
    val verifies = mutableListOf<String>()
    val looks = mutableListOf<Map<String, Fingerprint>>()
    val afterLooks = mutableListOf<Map<String, Fingerprint>>()
    val lookAfterAnswers = HashMap<String, CopyLook>()
    val etags = HashMap<String, String>()
    val lookTags = mutableListOf<Map<String, String>>()
    val afterLookTags = mutableListOf<Map<String, String>>()

    /** Object paths the last backup check found missing (the package's lost list): never there, whatever else is known of them. */
    val lost = HashSet<String>()

    /** Another tag given for [p] than the object's now. */
    private fun rewritten(p: String, tags: Map<String, String>) = tags[p]?.let { it != etags[p] } == true

    /** Runs once at the next look, before it answers: something that happens in the bucket meanwhile. */
    var onLook: (() -> Unit)? = null

    /** Runs at each read-back, before it answers, with the object's path: something that happens on the phone meanwhile. */
    var onVerify: ((String) -> Unit)? = null

    override fun verify(objectPath: String, size: Long, stop: () -> Boolean): BucketRead {
        verifies += objectPath
        onVerify?.invoke(objectPath)
        meteredAfterVerifies?.let { if (verifies.size >= it) metered = true }
        answers[objectPath]?.let { return it }
        if (objectPath in lost) return BucketRead.Missing
        val b = copies[objectPath] ?: return BucketRead.Missing
        if (b.size.toLong() != size) return BucketRead.OtherSize(b.size.toLong())
        return BucketRead.Whole(Fingerprint.of(ByteArrayInputStream(b)), etags[objectPath].orEmpty(), ReadLevel.WHOLE)
    }

    override fun look(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> {
        onLook?.let {
            onLook = null
            it()
        }
        looks += expected
        lookTags += tags
        return expected.mapValues { (p, want) ->
            lookAnswers[p] ?: when {
                p in lost || copies[p] == null -> CopyLook.MISSING
                Fingerprint.of(ByteArrayInputStream(copies.getValue(p))) != want || rewritten(p, tags) -> CopyLook.OTHER_SIZE
                else -> CopyLook.THERE
            }
        }
    }

    /** Object paths a lifecycle rule moved to an archive: their length and tag are as they were, and no read reaches them. */
    val archived = HashSet<String>()

    /** The paths of each strict look ([lookStrict]), in order. */
    val strictLooks = mutableListOf<Set<String>>()

    /** As the real one: [look], and never there without the upload's tag given, or for an archived object. */
    override fun lookStrict(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> {
        strictLooks += expected.keys.toSet()
        return look(expected, tags).mapValues { (p, l) -> if (l == CopyLook.THERE && (tags[p] == null || p in archived)) CopyLook.NOT_CHECKED else l }
    }

    /** As the real one: what each `HEAD` proves (gone, changed), whatever [lookAnswers] says of the list; nothing when it cannot be made. */
    override fun lookAfter(expected: Map<String, Fingerprint>, tags: Map<String, String>): Map<String, CopyLook> {
        afterLooks += expected
        afterLookTags += tags
        if (metered || closed) return expected.mapValues { CopyLook.NOT_CHECKED }
        return expected.mapValues { (p, want) ->
            lookAfterAnswers[p] ?: when {
                copies[p] == null -> CopyLook.MISSING
                Fingerprint.of(ByteArrayInputStream(copies.getValue(p))) != want || rewritten(p, tags) -> CopyLook.OTHER_SIZE
                else -> CopyLook.THERE
            }
        }
    }

    override fun unmetered(): Boolean = !metered && !closed

    override fun close() {
        closed = true
    }

    companion object {
        /** A bucket destination: the cloud target id, the repository's stamp, no tree and no volume. */
        val DEST = FreeUpDestination(target = "cloud:s3.example.invalid/photos/", stamp = "repo:" + "ab".repeat(32), treeUri = "", name = "Holiday bucket", volumeId = "")

        /** The object path a backup to a bucket records for [item] (any 64 lower-case hex characters will do here). */
        fun pathOf(id: Long): String = "o/" + "%064x".format(id)
    }
}

/** The ledger row and source of [item] as the backup would have written them, with its copy at [destPath]. */
fun backedUp(item: MediaItem, destPath: String = "2025/11/${item.name}"): Pair<BackupSource, BackupRecord> {
    val key = item.relativePath + item.name
    val source = BackupSource(key, item.name, item.relativePath, item.sizeBytes, item.modifiedSec * 1000, item.takenMs, item.id, item.mime)
    return source to BackupRecord(key, item.sizeBytes, item.modifiedSec * 1000, destPath, FakeClock.NOW - 100 * FakeClock.DAY)
}

fun candidate(item: MediaItem, destPath: String = "2025/11/${item.name}", group: String = ""): FreeUpCandidate {
    val (s, r) = backedUp(item, destPath)
    return FreeUpCandidate(item, s, r, group)
}

fun storeIn(dir: File): FreeUpStore = FreeUpStore(File(dir, FreeUpStore.DIR))
