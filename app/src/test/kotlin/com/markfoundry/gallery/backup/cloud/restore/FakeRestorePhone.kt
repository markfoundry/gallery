package com.markfoundry.gallery.backup.cloud.restore

import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.BackupSource
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * The phone's library in memory, as MediaStore would answer a restore: rows with their bytes (and, for a photo with a location, the
 * redacted view an app without location access gets), Trash, and every read counted. The backup keys come from the real
 * [BackupSelection.sources] over the rows, never from anything the restore worked out.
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

    fun mediaItems(): List<MediaItem> = items.values.map { i ->
        val r = i.row
        MediaItem(
            id = r.mediaId, isVideo = r.video, mime = i.mime, name = r.name, takenMs = r.takenMs, dateSource = DateSource.TAKEN, sizeBytes = r.sizeBytes,
            width = 0, height = 0, durationMs = 0, bucket = r.relativePath.trimEnd('/').substringAfterLast('/'), relativePath = r.relativePath, favorite = false,
            expiresSec = if (r.trashed) 1_800_000_000L else 0, modifiedSec = r.modifiedMs / 1000, untyped = r.untyped,
        )
    }

    /** What a backup of every folder takes now: the real selection rule. */
    fun sources(): List<BackupSource> {
        val all = mediaItems()
        return BackupSelection.sources(all, all.mapTo(HashSet()) { Albums.keyOf(it) })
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
}
