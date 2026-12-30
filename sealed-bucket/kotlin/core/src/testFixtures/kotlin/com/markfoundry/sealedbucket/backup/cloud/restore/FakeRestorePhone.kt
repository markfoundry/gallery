package com.markfoundry.sealedbucket.backup.cloud.restore

import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.Fingerprint
import com.markfoundry.sealedbucket.domain.BackupSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlin.random.Random

/**
 * The phone's library in memory, as MediaStore would answer a restore: rows with their bytes (and, for a photo with a location, the
 * redacted view an app without location access gets), Trash, and every read counted. The backup keys come from [sources], the app's
 * selection rule over the rows, never from anything the restore worked out. Hidden pending rows hold what was written and what of it
 * was synced; [crash] is a kill (what was not synced is not what was written), and every publish keeps the bytes it showed.
 */
open class FakeRestorePhone : PhoneSide {
    class Item(var row: PhoneRow, var bytes: ByteArray, var redacted: ByteArray?, val mime: String)

    val items = LinkedHashMap<Long, Item>()
    var everything = true
    var originals = true
    var nextId = 100L

    /** Every hash read, in order: (media id, view). */
    val reads = ArrayList<Pair<Long, View>>()

    /** Runs inside a read, before the bytes are hashed (a test changes the row there). */
    var duringRead: ((Item, View) -> Unit)? = null
    var unreadable: Set<Long> = emptySet()
    var libraryFails = false
    var sizeQueryFails = false

    /** Throws [NoLocationAccess] on the next original read. */
    var locationLostOnRead = false

    fun add(
        name: String,
        bytes: ByteArray,
        folder: String = "DCIM/Camera/",
        modifiedMs: Long = 1_700_000_000_000L,
        takenMs: Long = 1_690_000_000_000L,
        trashed: Boolean = false,
        redacted: ByteArray? = null,
        mime: String = "image/jpeg",
        id: Long = nextId++,
    ): PhoneRow {
        require(modifiedMs % 1000 == 0L) { "MediaStore keeps seconds" }
        val row = PhoneRow(id, folder, name, bytes.size.toLong(), modifiedMs, generation = 1, takenMs = takenMs, trashed = trashed, video = mime.startsWith("video/"))
        items[id] = Item(row, bytes, redacted, mime)
        nextId = maxOf(nextId, id + 1)
        return row
    }

    fun item(id: Long): Item = items.getValue(id)

    /** The file changed in place (an edit): new bytes, a new modified time, a new generation. */
    fun edit(id: Long, bytes: ByteArray, modifiedMs: Long) {
        val it = item(id)
        it.bytes = bytes
        it.redacted = null
        it.row = it.row.copy(sizeBytes = bytes.size.toLong(), modifiedMs = modifiedMs, generation = it.row.generation + 1)
    }

    fun touch(id: Long) {
        val it = item(id)
        it.row = it.row.copy(generation = it.row.generation + 1)
    }

    /**
     * What a backup of every folder takes now, built as the app's `BackupSelection.sources` builds it from the library (an app test,
     * RestorePhoneSelectionTest, holds the two to the same values): nothing from Trash and no negative id, whole seconds, the date taken
     * else the modified time, and a key two files share becomes "key#id" for both.
     */
    fun sources(): List<BackupSource> {
        val out = items.values.filter { !it.row.trashed && it.row.mediaId >= 0 }.map { i ->
            val r = i.row
            val modifiedMs = r.modifiedMs / 1000 * 1000
            BackupSource(
                key = r.relativePath + r.name, name = r.name, relativePath = r.relativePath, sizeBytes = r.sizeBytes, modifiedMs = modifiedMs,
                dateMs = if (r.takenMs > 0) r.takenMs else maxOf(modifiedMs, 0L), mediaId = r.mediaId, mime = i.mime, untyped = r.untyped,
            )
        }
        val shared = out.groupingBy { it.key }.eachCount().filterValues { it > 1 }.keys
        return out.map { if (it.key in shared) it.copy(key = "${it.key}#${it.mediaId}") else it }
    }

    override fun seesEverything() = everything

    override fun readsOriginals() = originals

    override fun library(): List<BackupSource> {
        if (libraryFails) throw IOException("no answer")
        return sources()
    }

    override fun sameSize(sizeBytes: Long): List<PhoneRow> {
        if (sizeQueryFails) throw IOException("no answer")
        return items.values.map { it.row }.filter { it.sizeBytes == sizeBytes }
    }

    override fun row(row: PhoneRow): PhoneRow? = items[row.mediaId]?.row

    override fun hash(row: PhoneRow, view: View): Fingerprint {
        reads += row.mediaId to view
        if (view == View.ORIGINAL && locationLostOnRead) throw NoLocationAccess()
        val item = items[row.mediaId] ?: throw IOException("gone")
        if (row.mediaId in unreadable) throw IOException("cannot be read")
        duringRead?.invoke(item, view)
        val bytes = if (view == View.REDACTED) item.redacted ?: item.bytes else item.bytes
        return ByteArrayInputStream(bytes).use { Fingerprint.of(it) }
    }

    // ------------------------------------------------------------------------------------------------- the restore's writes

    class Pending(val folder: String, val name: String, val mime: String, val takenMs: Long) {
        var bytes = ByteArray(0)
        var synced = 0

        /** The file's time, when one was set ([keepDate]): the publish scan takes it as DATE_MODIFIED (whole seconds). */
        var timeMs: Long? = null
    }

    val pending = LinkedHashMap<String, Pending>()

    /** Published rows by the Uri they had while hidden (the Uri stays the row's address). */
    val published = LinkedHashMap<String, Long>()

    /** The bytes of every publish, as the row held them at that moment: no unverified file may ever be among them. */
    val publishes = ArrayList<ByteArray>()

    /** Every change the restore made, in order. */
    val events = ArrayList<String>()

    /** Called with each change before it is made (a test stops the "process" there). */
    var onEvent: (String) -> Unit = {}

    var free = 64L shl 30
    var refusedFolders: Set<String> = emptySet()
    var createFails = false
    var publishFails = false

    /** A phone that does not let the file's time be set ([keepDate] answers false), or whose call throws (it never should). */
    var dateRefused = false
    var dateThrows = false

    /** Every file time asked for: (Uri, time). */
    val dates = ArrayList<Pair<String, Long>>()

    /** The size a publish reads back differs from the file's by this much (a phone that shows the file otherwise). */
    var shownSizeOff = 0L

    /** A cut that does nothing (a phone port whose truncate is lost). */
    var cutIgnored = false

    /** A write that would take a pending file past this many bytes fails as a full disk. */
    var fullAt: Long? = null

    /** Writes fail (not a full disk) after this many bytes of a file. */
    var writeFailsAt: Long? = null

    /** DATE_MODIFIED a publish gives when no file time was set (MediaStore's own time). */
    var nowMs = 1_800_000_000_000L
    private var uris = 1

    private fun event(what: String) {
        onEvent(what)
        events += what
    }

    /** A kill: past what was synced, a pending file holds bytes nobody wrote. */
    fun crash() {
        for (p in pending.values) p.bytes = p.bytes.copyOf(p.synced) + Random(p.synced).nextBytes(777)
    }

    override fun freeBytes() = free

    override fun create(entry: CloudEntry): String {
        event("create")
        if (createFails) throw IOException("refused")
        val folder = listOf(entry.folder, "Pictures/Restored/" + entry.folder, "Pictures/Restored/").first { it.isNotEmpty() && it !in refusedFolders }
        val uri = "content://media/external_primary/images/media/" + (9000 + uris++)
        pending[uri] = Pending(folder, entry.name, entry.mime, entry.takenMs)
        return uri
    }

    override fun look(uri: String): RowState {
        pending[uri]?.let { return RowState.Pending(it.bytes.size.toLong()) }
        val id = published[uri] ?: return RowState.Gone
        return if (id in items) RowState.Published(publishedRow(id)) else RowState.Gone
    }

    override fun open(uri: String): PendingFile? = pending[uri]?.let { OpenFile(it) }

    override fun keepDate(uri: String, timeMs: Long): Boolean {
        event("date")
        dates += uri to timeMs
        if (dateThrows) throw IOException("the file layer failed")
        val p = pending[uri] ?: return false
        if (dateRefused) return false
        p.timeMs = timeMs
        return true
    }

    override fun publish(uri: String): PublishedRow {
        event("publish")
        val p = pending[uri] ?: throw IOException("no hidden row")
        if (publishFails) throw IOException("refused")
        publishes += p.bytes.copyOf()
        pending.remove(uri)
        // MediaStore never overwrites: a name taken in the folder gets " (1)".
        val taken = items.values.filter { it.row.relativePath.equals(p.folder, true) }.map { it.row.name.lowercase(Locale.ROOT) }.toSet()
        var name = p.name
        var n = 1
        while (name.lowercase(Locale.ROOT) in taken) name = p.name.substringBeforeLast('.') + " (${n++})" + (if ('.' in p.name) "." + p.name.substringAfterLast('.') else "")
        val row = add(name, p.bytes, folder = p.folder, modifiedMs = p.timeMs?.let { it / 1000 * 1000 } ?: nowMs, takenMs = p.takenMs, mime = p.mime)
        published[uri] = row.mediaId
        return publishedRow(row.mediaId).let { it.copy(sizeBytes = it.sizeBytes + shownSizeOff) }
    }

    override fun delete(uri: String) {
        event("delete")
        pending.remove(uri)
        published.remove(uri)?.let { items.remove(it) }
    }

    /** The row as a publish reads it back, with the key the real backup rule gives it. */
    fun publishedRow(id: Long): PublishedRow {
        val r = item(id).row
        return PublishedRow(r.mediaId, r.relativePath, r.name, r.sizeBytes, r.modifiedMs, sources().single { it.mediaId == id }.key)
    }

    /** The library files whose bytes are [bytes], out of Trash. */
    fun copiesOf(bytes: ByteArray): List<PhoneRow> = items.values.filter { !it.row.trashed && it.bytes.contentEquals(bytes) }.map { it.row }

    private inner class OpenFile(private val p: Pending) : PendingFile {
        override fun length() = p.bytes.size.toLong()

        override fun cut(length: Long) {
            event("cut")
            if (cutIgnored) return
            p.bytes = p.bytes.copyOf(minOf(length, p.bytes.size.toLong()).toInt())
            p.synced = minOf(p.synced, p.bytes.size)
        }

        override fun read(): InputStream = ByteArrayInputStream(p.bytes.copyOf())

        override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) {
            event("write")
            val end = position + length
            fullAt?.let { if (end > it) throw PhoneFull() }
            writeFailsAt?.let { if (end > it) throw IOException("the write failed") }
            if (end > p.bytes.size) p.bytes = p.bytes.copyOf(end.toInt())
            System.arraycopy(bytes, offset, p.bytes, position.toInt(), length)
        }

        override fun sync() {
            event("sync")
            p.synced = p.bytes.size
        }

        override fun close() = Unit
    }
}
