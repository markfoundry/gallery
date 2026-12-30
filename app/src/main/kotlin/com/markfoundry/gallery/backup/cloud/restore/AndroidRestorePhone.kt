package com.markfoundry.gallery.backup.cloud.restore

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.markfoundry.gallery.actions.Fingerprint
import com.markfoundry.gallery.actions.MediaFolders
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaQuery
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.sealedbucket.domain.BackupSource
import com.markfoundry.gallery.isOutOfSpace
import com.markfoundry.sealedbucket.backup.cloud.restore.NoLocationAccess
import com.markfoundry.sealedbucket.backup.cloud.restore.PendingFile
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneFull
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneRow
import com.markfoundry.sealedbucket.backup.cloud.restore.PhoneSide
import com.markfoundry.sealedbucket.backup.cloud.restore.PublishedRow
import com.markfoundry.sealedbucket.backup.cloud.restore.RowState
import com.markfoundry.sealedbucket.backup.cloud.restore.View
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.Locale
import kotlin.math.abs
import android.provider.MediaStore.MediaColumns as C

/**
 * The phone's side of a restore ([PhoneSide]) on MediaStore. **It writes to the owner's photo library, so every write is guarded twice**: by this
 * class (it looks at the row first) and by the call itself (an update or delete that names only a hidden row of this app). The rules:
 * - A restored file is written into a **new hidden row** (`IS_PENDING = 1`) and nowhere else; an existing row is never opened for writing, so
 *   nothing is overwritten (a name taken in the folder is MediaStore's to change, " (1)"). Folders are tried in order: the one the file came
 *   from, `Pictures/Restored/<it>`, `Pictures/Restored/`, in the table its type and folder need (`MediaFolders.anyType`).
 * - **Only a hidden row of this app is ever deleted or published**; a row that is shown, or another app's, is refused with an [IOException].
 * - A hidden row's length is its file's, never the SIZE column (MediaStore does not keep that up to date while a row is hidden).
 * - The photo's date is kept by the hidden file's time ([keepDate]), only on a hidden row of this app; a phone that refuses changes nothing else.
 * - A published row is read back as a backup sees it: [PublishedRow.key] is the key `BackupSelection.sources` gives it now (`key#id` when another
 *   file has the folder and name) and [PublishedRow.modifiedMs] is DATE_MODIFIED read after the publish.
 * - Every failure is an [IOException] ([PhoneFull] for a full disk, [NoLocationAccess] for location access taken back, [InterruptedIOException]
 *   for an interrupt): the engine classifies nothing else.
 * Not [com.markfoundry.gallery.actions.LibraryCopies], which removes a half-made row itself and says nothing of why. Logs nothing: no name, folder
 * or Uri may reach a log, and the engine logs the counts.
 */
class AndroidRestorePhone internal constructor(private val store: RestoreStore) : PhoneSide {
    constructor(context: Context) : this(ResolverStore(context.applicationContext))

    override fun seesEverything(): Boolean = store.access() == Access.FULL

    override fun readsOriginals(): Boolean = store.readsLocation()

    override fun library(): List<BackupSource> = sourcesOf(io { store.library() })

    override fun sameSize(sizeBytes: Long): List<PhoneRow> =
        io { store.sameSize(sizeBytes) }.filter { !it.pending && it.sizeBytes == sizeBytes }.map(::phoneRow)

    override fun row(row: PhoneRow): PhoneRow? = io { store.byId(row.mediaId) }?.takeIf { !it.pending }?.let(::phoneRow)

    override fun hash(row: PhoneRow, view: View): Fingerprint {
        if (view == View.ORIGINAL && !store.readsLocation()) throw NoLocationAccess()
        val input = try {
            store.openRead(row, view)
        } catch (e: IOException) {
            throw e
        } catch (e: UnsupportedOperationException) {
            // MediaProvider's answer to a request for the original without the permission.
            if (view == View.ORIGINAL) throw NoLocationAccess(e)
            throw IOException("the view could not be read", e)
        } catch (e: SecurityException) {
            if (view == View.ORIGINAL && !store.readsLocation()) throw NoLocationAccess(e)
            throw IOException("refused", e)
        } catch (e: RuntimeException) {
            throw IOException("the file could not be opened", e)
        }
        return input.use { io { Fingerprint.of(it) } }
    }

    // --------------------------------------------------------------------------------------------------------------- writing

    override fun freeBytes(): Long = try {
        store.freeBytes()
    } catch (e: RuntimeException) {
        // Not known: nothing is written on a guess.
        0L
    }

    override fun create(entry: CloudEntry): String {
        for (folder in foldersFor(entry.folder)) {
            val uri = try {
                io { store.insert(NewRow(tableFor(folder, entry.mime), entry.name, entry.mime, folder, entry.takenMs.coerceAtLeast(0))) }
            } catch (e: FolderRefused) {
                continue
            }
            // The row must be a hidden one of this app before its Uri is handed out to be written (a row that cannot be looked at now is checked again by open()).
            val made = try {
                io { store.row(uri) }
            } catch (e: IOException) {
                return uri
            }
            if (made == null || !made.pending || made.owner != store.ownPackage) throw IOException("the new row is not a hidden row of this app")
            return uri
        }
        throw IOException("no folder took the file")
    }

    override fun look(uri: String): RowState {
        val row = io { store.row(uri) } ?: return RowState.Gone
        // A row that is not this app's is not the restore's, whatever Uri the queue holds: it is never written, published or deleted.
        if (row.owner != store.ownPackage) return RowState.Gone
        if (row.pending) return RowState.Pending(io { store.openFile(uri).use { it.size() } })
        return RowState.Published(readBack(row))
    }

    override fun open(uri: String): PendingFile? {
        val row = io { store.row(uri) } ?: return null
        if (!row.pending || row.owner != store.ownPackage) return null
        return HiddenFile(io { store.openFile(uri) })
    }

    override fun keepDate(uri: String, timeMs: Long): Boolean {
        if (timeMs <= 0) return false
        return try {
            // Looked at first, and the store's own look names only a hidden row of this app: a shown row's or another app's file is never touched.
            val row = io { store.row(uri) } ?: return false
            if (!row.pending || row.owner != store.ownPackage) return false
            io { store.setFileTime(uri, timeMs) }
        } catch (e: IOException) {
            // Refused (no path, the file layer said no): the file is published with the time it has.
            false
        }
    }

    override fun publish(uri: String): PublishedRow {
        val row = io { store.row(uri) } ?: throw IOException("no such row")
        if (row.owner != store.ownPackage) throw IOException("not a row of this app")
        if (!row.pending) throw IOException("not a hidden row")
        val changed = io { store.publish(uri) }
        if (changed != 1) throw IOException("the publish changed $changed rows")
        // Read back after the publish: DATE_MODIFIED and SIZE are what MediaStore's scan of the shown file set.
        val shown = io { store.row(uri) } ?: throw IOException("the row went at its publish")
        if (shown.pending) throw IOException("the row is still hidden")
        return readBack(shown)
    }

    override fun delete(uri: String) {
        // Looked at first, and the delete itself names only a hidden row of this app: a row that is shown, or another app's, is refused and stays.
        val row = io { store.row(uri) } ?: return
        if (!row.pending || row.owner != store.ownPackage) throw IOException("not a hidden row of this app")
        if (io { store.deleteHidden(uri) } > 0) return
        // It changed between the look and the delete: gone is fine, anything else stays.
        if (io { store.row(uri) } != null) throw IOException("the row was not deleted")
    }

    override fun sweepUntracked(tracked: Set<String>, waiting: List<CloudEntry>) {
        if (waiting.isEmpty()) return
        val trackedIds = tracked.mapNotNullTo(HashSet(), ::idOf)
        val startedMs = store.processStartMs()
        for ((uri, row) in io { store.ownPending() }) {
            if (row.id in trackedIds || !row.pending || row.owner != store.ownPackage) continue
            // Made by this process: a write of another part of the app may be going on in it.
            if (row.addedSec * 1000 >= startedMs) continue
            if (waiting.none { it.folderTakes(row.relativePath) && namedAs(row.name, it.name) }) continue
            // The restore saves a Uri before it writes a byte, so an orphan of its own is empty.
            if (io { store.openFile(uri).use { it.size() } } != 0L) continue
            io { store.deleteHidden(uri) }
        }
    }

    // --------------------------------------------------------------------------------------------------------------- helpers

    /** A shown row as a backup would take it: the key, size and modified time of `BackupSelection.sources` over every file of its name. */
    private fun readBack(row: StoreRow): PublishedRow {
        val source = sourcesOf(io { store.named(row.name) }).firstOrNull { it.mediaId == row.id }
        val modifiedMs = row.modifiedSec * 1000
        // Not in the library as a backup sees it (in Trash, a hidden folder): no backup takes it, and the plain key is what it would have alone.
        return PublishedRow(row.id, row.relativePath, row.name, source?.sizeBytes ?: row.sizeBytes, source?.modifiedMs ?: modifiedMs, source?.key ?: (row.relativePath + row.name))
    }

    private fun CloudEntry.folderTakes(path: String): Boolean = foldersFor(folder).any { it.equals(path, ignoreCase = true) }

    /** One open file of a hidden row: positioned reads and writes (no shared offset), a cut that only shortens. */
    private class HiddenFile(private val f: StoreFile) : PendingFile {
        override fun length(): Long = io { f.size() }

        override fun cut(length: Long) = io {
            if (length < 0) throw IOException("a negative length")
            if (f.size() > length) f.truncate(length)
            // A file shorter than what is kept is not what was written: the caller's read of the kept part finds that.
            if (f.size() > length) throw IOException("the file was not cut")
        }

        override fun read(): InputStream = object : InputStream() {
            private var at = 0L

            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = io { f.read(at, b, off, len) }
                if (n <= 0) return -1
                at += n
                return n
            }
        }

        override fun write(position: Long, bytes: ByteArray, offset: Int, length: Int) = io {
            var done = 0
            while (done < length) {
                val n = f.write(position + done, bytes, offset + done, length - done)
                if (n <= 0) throw IOException("the write took nothing")
                done += n
            }
        }

        override fun sync() = io { f.sync() }

        override fun close() = io { f.close() }
    }

    internal companion object {
        /** Where a file goes when Android does not let an app write the folder it came from (owner decision 6). */
        const val RESTORED = "Pictures/Restored/"

        /** Every library file a backup could take, keyed as a backup keys it (every folder, so the `key#id` rule sees every file of a name). */
        fun sourcesOf(items: List<MediaItem>): List<BackupSource> = BackupSelection.sources(items, items.mapTo(HashSet()) { Albums.keyOf(it) })

        /**
         * The folders a restored file is tried in, in order (design 3.5 step 3): its own, then under [RESTORED], then [RESTORED]. Never the top of storage
         * itself, and a folder with a `.` or `..` part only ever goes to [RESTORED] (no path is built from it).
         */
        fun foldersFor(folder: String): List<String> {
            val parts = folder.trim().split('/').filter { it.isNotBlank() }
            if (parts.any { it.trim() == "." || it.trim() == ".." }) return listOf(RESTORED)
            val d = if (parts.isEmpty()) "" else parts.joinToString("/", postfix = "/")
            return listOfNotNull(d.takeIf { MediaFolders.takes(it, move = false) }, RESTORED + d, RESTORED).distinct()
        }

        /** The table a new row of [mime] in [folder] goes in: Download/ and Documents/ take any type only through the Files table. */
        fun tableFor(folder: String, mime: String): StoreTable = when {
            MediaFolders.anyType(folder) -> StoreTable.FILES
            mime.startsWith("video/") -> StoreTable.VIDEO
            else -> StoreTable.IMAGES
        }

        /** [name] is [wanted], or the name MediaStore gives it on a clash ("IMG_1 (2).jpg"), without case. */
        fun namedAs(name: String, wanted: String): Boolean {
            if (name.equals(wanted, ignoreCase = true)) return true
            val dot = wanted.lastIndexOf('.')
            val stem = if (dot > 0) wanted.substring(0, dot) else wanted
            val ext = if (dot > 0) wanted.substring(dot) else ""
            return Regex(Regex.escape(stem) + """ \([0-9]{1,4}\)""" + Regex.escape(ext), RegexOption.IGNORE_CASE).matches(name)
        }

        /** The row id at the end of a content Uri. */
        fun idOf(uri: String): Long? = uri.substringAfterLast('/').toLongOrNull()

        fun phoneRow(r: StoreRow): PhoneRow {
            val untyped = r.mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_NONE
            val video = r.mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO || (untyped && r.mime.startsWith("video/"))
            return PhoneRow(r.id, r.relativePath, r.name, r.sizeBytes, r.modifiedSec * 1000, r.generation, r.takenMs, r.trashed, video = video, untyped = untyped)
        }

        /** [block] with anything it throws that is not an [IOException] made one: the engine classifies only those. */
        inline fun <T> io(block: () -> T): T = try {
            block()
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            if (e.isOutOfSpace()) throw PhoneFull(e)
            throw IOException("MediaStore failed", e)
        }
    }
}

// ------------------------------------------------------------------------------------------------------------- the MediaStore seam

/** One MediaStore row as the restore reads it. [sizeBytes] -1: MediaStore gave none. [takenMs] 0: no DATE_TAKEN. */
internal data class StoreRow(
    val id: Long,
    val relativePath: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedSec: Long,
    val generation: Long,
    val takenMs: Long,
    val addedSec: Long,
    val mediaType: Int,
    val mime: String,
    val pending: Boolean,
    val trashed: Boolean,
    val owner: String?,
)

internal enum class StoreTable { IMAGES, VIDEO, FILES }

/** What a new hidden row is made with. [takenMs] 0: no DATE_TAKEN is given. */
internal data class NewRow(val table: StoreTable, val name: String, val mime: String, val folder: String, val takenMs: Long)

/** An open file of a hidden row: positioned reads and writes, no shared offset. Failures are [IOException] ([PhoneFull] for a full disk). */
internal interface StoreFile : Closeable {
    fun size(): Long

    fun truncate(length: Long)

    /** Up to [length] bytes at [position]: how many, 0 or less at the end. */
    fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int

    fun write(position: Long, from: ByteArray, offset: Int, length: Int): Int

    fun sync()
}

/** MediaStore does not let an app put a row in that folder (the top of storage, another app's `Android/media/` folder): the next one is tried. */
internal class FolderRefused(cause: Throwable? = null) : IOException("the folder is not one this app may write", cause)

/**
 * The MediaStore calls a restore makes, and nothing more ([ResolverStore] on the phone, a fake in the tests). Rows of the restore are named by
 * their content Uri, as the queue keeps them.
 */
internal interface RestoreStore {
    val ownPackage: String

    fun access(): Access

    fun readsLocation(): Boolean

    /** The library ([MediaSource.read]); [IOException] when it could not be read. */
    fun library(): List<MediaItem>

    /** The library's items named exactly [name] in any folder, read as [library] reads them. */
    fun named(name: String): List<MediaItem>

    /** Photo and video rows of exactly [sizeBytes] bytes, Trash included, hidden rows not. */
    fun sameSize(sizeBytes: Long): List<StoreRow>

    /** The library row [id] (Trash included); null when it has none. */
    fun byId(id: Long): StoreRow?

    /** The row of [uri], hidden and in Trash included; null when there is none. */
    fun row(uri: String): StoreRow?

    /** This app's own hidden rows, each with its Uri. */
    fun ownPending(): List<Pair<String, StoreRow>>

    /** [row]'s bytes as [view]: the original (`setRequireOriginal`), or the view without the location (`getRedactedUri`). */
    fun openRead(row: PhoneRow, view: View): InputStream

    /** A new hidden row; its Uri. [FolderRefused] when MediaStore refuses the folder, [PhoneFull] when there is no room. */
    fun insert(row: NewRow): String

    /** The file of the hidden row [uri], open to read and write (`rw`: never truncated on open). */
    fun openFile(uri: String): StoreFile

    /**
     * The file time of [uri] set to [timeMs] **only while it is a hidden row of this app** (the look-up of its path names both), through the file
     * layer, and read back: true only when it took.
     */
    fun setFileTime(uri: String, timeMs: Long): Boolean

    /** `IS_PENDING = 0` on [uri] **only while it is a hidden row of this app** (the update names both): the rows changed. */
    fun publish(uri: String): Int

    /** Deletes [uri] **only while it is a hidden row of this app** (the delete names both): the rows deleted. */
    fun deleteHidden(uri: String): Int

    fun freeBytes(): Long

    /** When this process began (wall clock, ms). */
    fun processStartMs(): Long
}

/** [RestoreStore] on this phone's MediaStore (the primary volume for new rows). Checked on the emulator, not in unit tests. */
internal class ResolverStore(private val app: Context) : RestoreStore {
    private val resolver = app.contentResolver

    override val ownPackage: String = app.packageName

    override fun access(): Access = MediaAccess.current(app)

    override fun readsLocation(): Boolean = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    override fun library(): List<MediaItem> = itemsOf(MediaSource.read(app))

    override fun named(name: String): List<MediaItem> = itemsOf(MediaSource.readNamed(app, name))

    private fun itemsOf(read: MediaRead): List<MediaItem> = when (read) {
        is MediaRead.Items -> read.items
        is MediaRead.Failed -> throw IOException("the library could not be read", read.cause)
    }

    override fun sameSize(sizeBytes: Long): List<StoreRow> {
        val cursor = MediaQuery.both("${C.SIZE} = ?") { selection ->
            resolver.query(FILES, COLUMNS, args(selection, arrayOf(sizeBytes.toString()), trashed = MediaStore.MATCH_INCLUDE), null)
        } ?: throw IOException("MediaStore gave no answer")
        return cursor.use(::rowsOf)
    }

    override fun byId(id: Long): StoreRow? {
        val cursor = resolver.query(FILES, COLUMNS, args("${C._ID} = ?", arrayOf(id.toString()), trashed = MediaStore.MATCH_INCLUDE), null)
            ?: throw IOException("MediaStore gave no answer")
        return cursor.use(::rowsOf).firstOrNull()
    }

    override fun row(uri: String): StoreRow? {
        val cursor = resolver.query(Uri.parse(uri), ITEM_COLUMNS, args(null, null, trashed = MediaStore.MATCH_INCLUDE, pending = MediaStore.MATCH_INCLUDE), null)
            ?: throw IOException("MediaStore gave no answer")
        return cursor.use(::rowsOf).firstOrNull()
    }

    override fun ownPending(): List<Pair<String, StoreRow>> {
        val cursor = resolver.query(FILES, COLUMNS, args("${C.OWNER_PACKAGE_NAME} = ?", arrayOf(ownPackage), trashed = MediaStore.MATCH_INCLUDE, pending = MediaStore.MATCH_ONLY), null)
            ?: throw IOException("MediaStore gave no answer")
        return cursor.use(::rowsOf).map { tableUri(it).let { t -> ContentUris.withAppendedId(t, it.id).toString() } to it }
    }

    override fun openRead(row: PhoneRow, view: View): InputStream {
        val uri = ContentUris.withAppendedId(
            when {
                row.untyped -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
                row.video -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            },
            row.mediaId,
        )
        val open = when (view) {
            View.ORIGINAL -> MediaStore.setRequireOriginal(uri)
            View.REDACTED -> MediaStore.getRedactedUri(resolver, uri) ?: throw IOException("MediaStore gave no view without the location")
        }
        return resolver.openInputStream(open) ?: throw FileNotFoundException("no stream")
    }

    override fun insert(row: NewRow): String {
        val values = ContentValues().apply {
            put(C.DISPLAY_NAME, row.name)
            put(C.MIME_TYPE, row.mime)
            put(C.RELATIVE_PATH, row.folder)
            put(C.IS_PENDING, 1)
            if (row.takenMs > 0) put(C.DATE_TAKEN, row.takenMs)
        }
        val table = when (row.table) {
            StoreTable.IMAGES -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            StoreTable.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            StoreTable.FILES -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = try {
            resolver.insert(table, values)
        } catch (e: IllegalArgumentException) {
            // MediaProvider's answer to a folder an app may not write ("Primary directory ... not allowed").
            throw FolderRefused(e)
        } ?: throw IOException("MediaStore made no row")
        return uri.toString()
    }

    override fun openFile(uri: String): StoreFile {
        val pfd = try {
            resolver.openFileDescriptor(Uri.parse(uri), "rw")
        } catch (e: FileNotFoundException) {
            if (e.isOutOfSpace()) throw PhoneFull(e)
            throw e
        } ?: throw IOException("no file for the row")
        return PfdFile(pfd)
    }

    override fun setFileTime(uri: String, timeMs: Long): Boolean {
        // The app's own hidden file, by the path MediaStore gives for it (Android 11 and later let an app reach its own media files this way).
        @Suppress("DEPRECATION") // DATA: the one way to the file's time; read only for this row
        val path = resolver.query(Uri.parse(uri), arrayOf(C.DATA), hiddenOfThisApp(), null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            ?: return false
        val file = File(path)
        return file.setLastModified(timeMs) && abs(file.lastModified() - timeMs) < FILE_TIME_SLACK_MS
    }

    override fun publish(uri: String): Int = resolver.update(Uri.parse(uri), ContentValues().apply { put(C.IS_PENDING, 0) }, hiddenOfThisApp())

    override fun deleteHidden(uri: String): Int = resolver.delete(Uri.parse(uri), hiddenOfThisApp())

    /** The one selection a publish and a delete may be made with: the row is hidden, and this app's. */
    private fun hiddenOfThisApp(): Bundle = args(HIDDEN_OF_THIS_APP, arrayOf(ownPackage), trashed = MediaStore.MATCH_INCLUDE, pending = MediaStore.MATCH_INCLUDE)

    override fun freeBytes(): Long {
        @Suppress("DEPRECATION") // the primary volume's own folder: where new rows are written
        val primary = Environment.getExternalStorageDirectory().usableSpace
        return if (primary > 0) primary else app.filesDir.usableSpace
    }

    override fun processStartMs(): Long = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())

    private fun tableUri(r: StoreRow): Uri = when (r.mediaType) {
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    private fun args(selection: String?, selectionArgs: Array<String>?, trashed: Int, pending: Int? = null) = Bundle().apply {
        if (selection != null) putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
        if (selectionArgs != null) putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trashed)
        if (pending != null) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, pending)
    }

    /** The rows of [c] by column name ([ITEM_COLUMNS] for a row's own Uri, which has no MEDIA_TYPE: its type then comes from the MIME type). */
    private fun rowsOf(c: Cursor): List<StoreRow> {
        val out = ArrayList<StoreRow>()
        fun at(name: String) = c.getColumnIndexOrThrow(name)
        val iId = at(C._ID)
        val iPath = at(C.RELATIVE_PATH)
        val iName = at(C.DISPLAY_NAME)
        val iSize = at(C.SIZE)
        val iMod = at(C.DATE_MODIFIED)
        val iGen = at(C.GENERATION_MODIFIED)
        val iTaken = at(C.DATE_TAKEN)
        val iAdded = at(C.DATE_ADDED)
        val iType = c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
        val iMime = at(C.MIME_TYPE)
        val iPending = at(C.IS_PENDING)
        val iTrashed = at(C.IS_TRASHED)
        val iOwner = at(C.OWNER_PACKAGE_NAME)
        while (c.moveToNext()) {
            val mime = c.getString(iMime).orEmpty().lowercase(Locale.ROOT)
            out += StoreRow(
                id = c.getLong(iId),
                relativePath = c.getString(iPath).orEmpty(),
                name = c.getString(iName).orEmpty(),
                sizeBytes = if (c.isNull(iSize)) -1L else c.getLong(iSize),
                modifiedSec = if (c.isNull(iMod)) 0L else c.getLong(iMod),
                generation = if (c.isNull(iGen)) -1L else c.getLong(iGen),
                takenMs = if (c.isNull(iTaken)) 0L else c.getLong(iTaken),
                addedSec = if (c.isNull(iAdded)) 0L else c.getLong(iAdded),
                mediaType = when {
                    iType >= 0 && !c.isNull(iType) -> c.getInt(iType)
                    mime.startsWith("image/") -> MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    mime.startsWith("video/") -> MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    else -> MediaStore.Files.FileColumns.MEDIA_TYPE_NONE
                },
                mime = mime,
                pending = !c.isNull(iPending) && c.getInt(iPending) == 1,
                trashed = !c.isNull(iTrashed) && c.getInt(iTrashed) == 1,
                owner = c.getString(iOwner),
            )
        }
        return out
    }

    /** A hidden row's file through its descriptor: `pread`, `pwrite`, `ftruncate` and `fsync`, which an interrupt does not break off half way. */
    private class PfdFile(private val pfd: ParcelFileDescriptor) : StoreFile {
        private val fd = pfd.fileDescriptor

        override fun size(): Long = os { Os.fstat(fd).st_size }

        override fun truncate(length: Long) = os { Os.ftruncate(fd, length) }

        override fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int = os { Os.pread(fd, into, offset, length, position) }

        override fun write(position: Long, from: ByteArray, offset: Int, length: Int): Int = os { Os.pwrite(fd, from, offset, length, position) }

        override fun sync() = os { Os.fsync(fd) }

        override fun close() = pfd.close()

        private inline fun <T> os(block: () -> T): T = try {
            block()
        } catch (e: ErrnoException) {
            throw when (e.errno) {
                OsConstants.ENOSPC, OsConstants.EDQUOT -> PhoneFull(e)
                OsConstants.EINTR -> InterruptedIOException("interrupted").also { it.initCause(e) }
                else -> IOException("the file could not be read or written", e)
            }
        }
    }

    private companion object {
        val FILES: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)

        const val HIDDEN_OF_THIS_APP = "${C.IS_PENDING} = 1 AND ${C.OWNER_PACKAGE_NAME} = ?"

        /** A file system that keeps whole seconds (or two) still keeps the date. */
        const val FILE_TIME_SLACK_MS = 2_000L

        /** What a row's own Uri (an image, a video or a file) is asked for. */
        val ITEM_COLUMNS = arrayOf(
            C._ID, C.RELATIVE_PATH, C.DISPLAY_NAME, C.SIZE, C.DATE_MODIFIED, C.GENERATION_MODIFIED, C.DATE_TAKEN, C.DATE_ADDED,
            C.MIME_TYPE, C.IS_PENDING, C.IS_TRASHED, C.OWNER_PACKAGE_NAME,
        )

        /** What the Files table is asked for: [ITEM_COLUMNS] and the media type. */
        val COLUMNS = ITEM_COLUMNS + MediaStore.Files.FileColumns.MEDIA_TYPE
    }
}
