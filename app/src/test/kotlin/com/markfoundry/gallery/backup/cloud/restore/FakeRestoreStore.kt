package com.markfoundry.gallery.backup.cloud.restore

import android.provider.MediaStore
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneFull
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneRow
import com.markfoundry.sealedbucket.backup.cloud.restore.View
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * MediaStore in memory, as a restore's writer meets it: rows of this app and of others, hidden and shown, in Trash or not, a SIZE column that a
 * hidden row does not keep up to date, " (1)" on a name taken in a folder (hidden rows included), folders Android refuses, a full disk. The
 * publish and the delete honour the selection the real calls carry (a hidden row of this app) unless [unguarded], which plays a call whose
 * selection was lost: the writer must refuse by itself then too.
 */
internal class FakeRestoreStore : RestoreStore {
    class Row(var row: StoreRow, var bytes: ByteArray, var redacted: ByteArray? = null, val volume: String = "external_primary")

    override val ownPackage = "com.markfoundry.gallery"
    val rows = LinkedHashMap<Long, Row>()
    var access = Access.FULL
    var location = true
    var free = 64L shl 30
    var startedMs = 1_800_000_000_000L
    var clockSec = 1_850_000_000L
    var nextId = 1000L
    var unguarded = false
    var refused: Set<String> = emptySet()
    var insertFails: Exception? = null
    var libraryFails = false
    var openReadFails: RuntimeException? = null
    var rowFails: RuntimeException? = null
    var publishAnswer: Int? = null

    /** The file layer does not let a file's time be set ([setFileTime] answers false). */
    var fileTimeRefused = false

    /** Every file time set, by row id: the publish scan takes it as DATE_MODIFIED. */
    val fileTimes = LinkedHashMap<Long, Long>()

    /** A phone that answers an insert of a taken name with the row already there (an overwrite), instead of a new name. */
    var insertReturnsTaken = false

    /** A write that would take a file past this many bytes fails as a full disk. */
    var fullAt: Long? = null
    val inserts = ArrayList<NewRow>()
    val syncs = ArrayList<Long>()

    /** The bytes of every row at the moment it was shown: no unverified file may ever be among them. */
    val published = ArrayList<ByteArray>()

    /** Told of each change before it is made ("made" after a new row exists, before its Uri is handed back): a test stops the "process" there. */
    var onCall: (String) -> Unit = {}

    fun uriOf(id: Long): String {
        val r = rows.getValue(id).row
        val table = when (r.mediaType) {
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> "images/media"
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> "video/media"
            else -> "file"
        }
        return "content://media/${rows.getValue(id).volume}/$table/$id"
    }

    private fun rowOf(uri: String): Row? = AndroidRestorePhone.idOf(uri)?.let { rows[it] }

    /** A shown row (another app's when [owner] says so). */
    fun add(
        name: String,
        bytes: ByteArray,
        folder: String = "DCIM/Camera/",
        owner: String? = "com.android.camera",
        pending: Boolean = false,
        trashed: Boolean = false,
        mime: String = "image/jpeg",
        addedSec: Long = clockSec,
        redacted: ByteArray? = null,
        volume: String = "external_primary",
    ): Long {
        val id = nextId++
        val type = if (mime.startsWith("video/")) MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO else MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
        rows[id] = Row(
            StoreRow(id, folder, name, if (pending) 0 else bytes.size.toLong(), clockSec, 1, 1_690_000_000_000, addedSec, type, mime, pending, trashed, owner),
            bytes, redacted, volume,
        )
        return id
    }

    fun bytesOf(id: Long): ByteArray = rows.getValue(id).bytes

    fun shown(): List<Row> = rows.values.filter { !it.row.pending }

    override fun access() = access

    override fun readsLocation() = location

    override fun library(): List<MediaItem> {
        if (libraryFails) throw IOException("no answer")
        return rows.values.filter { !it.row.pending && !it.row.trashed }.map { r ->
            val s = r.row
            MediaItem(
                id = s.id, isVideo = s.mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO, mime = s.mime, name = s.name, takenMs = s.takenMs,
                dateSource = DateSource.TAKEN, sizeBytes = s.sizeBytes, width = 0, height = 0, durationMs = 0,
                bucket = s.relativePath.trimEnd('/').substringAfterLast('/'), relativePath = s.relativePath, favorite = false, modifiedSec = s.modifiedSec,
            )
        }
    }

    override fun named(name: String): List<MediaItem> = library().filter { it.name == name }

    override fun sameSize(sizeBytes: Long): List<StoreRow> = rows.values.map { it.row }.filter { !it.pending && it.sizeBytes == sizeBytes }

    override fun byId(id: Long): StoreRow? = rows[id]?.row?.takeIf { !it.pending }

    override fun row(uri: String): StoreRow? {
        rowFails?.let { throw it }
        return rowOf(uri)?.row
    }

    override fun ownPending(): List<Pair<String, StoreRow>> =
        rows.values.filter { it.row.pending && (unguarded || it.row.owner == ownPackage) }.map { uriOf(it.row.id) to it.row }

    override fun openRead(row: PhoneRow, view: View): InputStream {
        openReadFails?.let { throw it }
        val r = rows[row.mediaId] ?: throw IOException("gone")
        return ByteArrayInputStream(if (view == View.REDACTED) r.redacted ?: r.bytes else r.bytes)
    }

    override fun insert(row: NewRow): String {
        insertFails?.let { throw it }
        if (row.folder in refused) throw FolderRefused()
        inserts += row
        if (insertReturnsTaken) rows.entries.firstOrNull { it.value.row.relativePath.equals(row.folder, true) && it.value.row.name.equals(row.name, true) }?.let { return uriOf(it.key) }
        // MediaStore never overwrites: a name taken in the folder of the phone's own storage (a hidden row's too) gets " (1)", " (2)" ...
        val taken = rows.values.filter { it.volume == "external_primary" && it.row.relativePath.equals(row.folder, true) }.map { it.row.name.lowercase(Locale.ROOT) }.toSet()
        var name = row.name
        var n = 1
        val dot = row.name.lastIndexOf('.')
        while (name.lowercase(Locale.ROOT) in taken) name = (if (dot > 0) row.name.substring(0, dot) else row.name) + " (${n++})" + (if (dot > 0) row.name.substring(dot) else "")
        val id = add(name, ByteArray(0), folder = row.folder, owner = ownPackage, pending = true, mime = row.mime)
        val r = rows.getValue(id)
        r.row = r.row.copy(takenMs = row.takenMs)
        onCall("made")
        return uriOf(id)
    }

    override fun openFile(uri: String): StoreFile {
        val r = rowOf(uri) ?: throw java.io.FileNotFoundException("no row")
        return object : StoreFile {
            override fun size() = r.bytes.size.toLong()

            override fun truncate(length: Long) {
                r.bytes = r.bytes.copyOf(minOf(length, r.bytes.size.toLong()).toInt())
            }

            override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
                if (position >= r.bytes.size) return 0
                val n = minOf(length.toLong(), r.bytes.size - position).toInt()
                System.arraycopy(r.bytes, position.toInt(), into, offset, n)
                return n
            }

            override fun write(position: Long, from: ByteArray, offset: Int, length: Int): Int {
                onCall("write")
                fullAt?.let { if (position + length > it) throw PhoneFull() }
                // A short write: the writer must go on until all of it is written.
                val n = if (length > 3) length - 3 else length
                val end = (position + n).toInt()
                if (end > r.bytes.size) r.bytes = r.bytes.copyOf(end)
                System.arraycopy(from, offset, r.bytes, position.toInt(), n)
                return n
            }

            override fun sync() {
                onCall("sync")
                syncs += r.row.id
            }

            override fun close() = Unit
        }
    }

    private fun hiddenOfThisApp(r: Row) = r.row.pending && r.row.owner == ownPackage

    override fun setFileTime(uri: String, timeMs: Long): Boolean {
        val r = rowOf(uri) ?: return false
        // The real look-up of the path names a hidden row of this app; [unguarded] plays one whose selection was lost.
        if (!unguarded && !hiddenOfThisApp(r)) return false
        onCall("time")
        if (fileTimeRefused) return false
        fileTimes[r.row.id] = timeMs
        return true
    }

    override fun publish(uri: String): Int {
        val r = rowOf(uri) ?: return 0
        if (!unguarded && !hiddenOfThisApp(r)) return 0
        onCall("publish")
        published += r.bytes.copyOf()
        // The scan of the shown file: its size, and its modified time is the file's (one set, or when it was last written: now).
        r.row = r.row.copy(pending = false, sizeBytes = r.bytes.size.toLong(), modifiedSec = fileTimes[r.row.id]?.let { it / 1000 } ?: clockSec, generation = r.row.generation + 1)
        // A MediaStore that says it changed another number of rows than one, whatever it did: that is not a publish.
        return publishAnswer ?: 1
    }

    override fun deleteHidden(uri: String): Int {
        val r = rowOf(uri) ?: return 0
        if (!unguarded && !hiddenOfThisApp(r)) return 0
        onCall("delete")
        rows.remove(r.row.id)
        return 1
    }

    override fun freeBytes() = free

    override fun processStartMs() = startedMs
}
