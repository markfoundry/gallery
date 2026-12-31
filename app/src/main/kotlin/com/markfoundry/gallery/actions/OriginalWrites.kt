package com.markfoundry.gallery.actions

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import androidx.exifinterface.media.ExifInterface
import coil3.SingletonImageLoader
import com.markfoundry.gallery.data.DateChange
import com.markfoundry.gallery.data.DateOverrideStore
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.fileDateMs
import com.markfoundry.gallery.freeup.InAppTrash
import com.markfoundry.gallery.isOutOfSpace
import com.markfoundry.gallery.ui.thumbs.ThumbVersions
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What [OriginalWrites] borrows from [MediaActions]: its write access and its system dialog. */
internal interface WriteGate {
    val canManage: Boolean

    /** One system write dialog for [items]: true allowed, false refused, null when it could not be shown. */
    suspend fun ask(items: List<MediaItem>): Boolean?

    /** The library changed (the shell reloads it). Main thread. */
    fun changed()
}

/** What a selection's date write did, and everything Undo needs, the dates kept in Photos included. */
class DateWriteResult internal constructor(
    val outcome: DateWriteOutcome,
    internal val cleared: DateChange,
    internal val kept: DateChange,
    internal val copyDates: DateChange,
) {
    /** Anything changed that Undo can put back: a file, a copy, or a date in Photos. */
    val undoable: Boolean get() = outcome.undo.isNotEmpty() || cleared.count > 0 || kept.count > 0 || copyDates.count > 0
}

/**
 * [OriginalPort.copyOriginal] into [to], with the failure said as a [ReplaceProblem] instead of thrown (null: it was copied). A file
 * that went away between opening the info sheet and the tap, or access taken back, is [ReplaceProblem.GONE]; a copy that ran out of
 * room in the cache is [ReplaceProblem.NO_SPACE]. Either used to escape as an exception and end the viewer.
 */
internal fun OriginalPort.copyOriginalOrProblem(item: MediaItem, to: File): ReplaceProblem? = try {
    if (copyOriginal(item, to)) null else ReplaceProblem.GONE
} catch (e: IOException) {
    if (e.isOutOfSpace()) ReplaceProblem.NO_SPACE else ReplaceProblem.GONE
} catch (_: SecurityException) {
    ReplaceProblem.GONE
}

/** How "Remove location" went. */
sealed interface LocationOutcome {
    /** The original's file has no location now; [undoable] while its backup is kept. */
    data class Removed(val undoable: Boolean) : LocationOutcome

    /** A copy without the location was added next to the original. */
    data class Copied(val copy: NewCopy) : LocationOutcome

    /** The file holds no location this could find (only what Android listed). */
    data object NoneFound : LocationOutcome

    /** Its location cannot be removed in place (a GIF with location in its XMP, a damaged file). */
    data object Unsupported : LocationOutcome

    data object Declined : LocationOutcome

    data class Failed(val problem: ReplaceProblem?) : LocationOutcome
}

/**
 * "Replace original" (editor), "Write to the file" (dates) and "Remove location" (info sheet) on the phone: MediaStore,
 * ExifInterface and the decoders behind [ReplaceEngine] and [FileDates]. Writes use the shell's access rules
 * ([WriteGate], from [MediaActions]): straight through with media management, else the system dialog. Backups live in
 * `no_backup/originals/` ([OriginalBackups]) and are swept at start ([recoverOnce]).
 */
class OriginalWrites internal constructor(
    context: Context,
    private val gate: WriteGate,
    /** What every entry point that can leave an original in the backups folder calls last ([sweepLater]); the tests count the calls. */
    private val arm: (OriginalBackups) -> Unit = { folder -> armExpiry(context.applicationContext, folder) },
    /** Where [WriteGate.changed] runs. */
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val recoveredFlag: AtomicBoolean = recovered,
) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    val backups = OriginalBackups(File(app.noBackupFilesDir, OriginalBackups.DIR))
    private val phone = Phone()
    private val engine = ReplaceEngine(phone, backups)
    private val dates = FileDates(Dates(), Dispatchers.IO)

    /** While a selection's dates are written or undone: thumbnails move per file, the library reloads once at the end. */
    @Volatile
    private var batch = false

    val canReadLocation: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Writes [file] over [item] and keeps the old bytes for Undo ([undoReplace]) for an hour. */
    suspend fun replace(item: MediaItem, file: File): ReplaceOutcome =
        withContext(Dispatchers.IO) { engine.replace(item, file, keep = true) }.also { sweepLater() }

    suspend fun undoReplace(item: MediaItem): ReplaceOutcome = withContext(Dispatchers.IO) { engine.undo(item) }.also { sweepLater() }

    fun canUndo(id: Long): Boolean = engine.canUndo(id)

    /** What Undo of [item] would do now, for the editor's label ([ReplaceEngine.undoPlan]). Reads files: off the main thread. */
    suspend fun undoPlan(item: MediaItem): UndoPlan = withContext(Dispatchers.IO) { engine.undoPlan(item) }.also { sweepLater() }

    /** What a Remove location of [item] now would do about its backup, for the words the dialog says ([ReplaceEngine.backupFor]). Reads the photo: off the main thread. */
    suspend fun backupFor(item: MediaItem): BackupPlan = withContext(Dispatchers.IO) { engine.backupFor(item) }.also { sweepLater() }

    /** A kept backup under an hour old, or a write of [id] that was not finished: the editor and Compress save a copy instead of writing over it. */
    fun holdsOriginal(id: Long): Boolean = backups.holdsOriginal(id, System.currentTimeMillis())

    /** [write], an in-place rewrite of [item] by this app that makes no backup (a turn): the photo is locked and a kept backup follows it ([ReplaceEngine.writeInPlace]). */
    suspend fun <T> writeInPlace(item: MediaItem, refused: () -> T, write: suspend () -> T): T = engine.writeInPlace(item, refused, write).also { sweepLater() }

    /** Kept backups an hour old go: when the app comes to the foreground, and an hour after a backup is made ([sweepLater]). */
    suspend fun sweepExpired() {
        withContext(Dispatchers.IO) { runCatching { engine.sweepExpired() } }
        sweepLater()
    }

    /**
     * The timer for the first kept backup that is still to expire (a backup made now, or one a settled write left), and a WorkManager job for the
     * same hour that runs when the app is not in front ([OriginalsExpiryWorker]); both delete only what is past its hour.
     */
    private fun sweepLater() = arm(backups)

    /** Once per process: old backups go and writes the app died in are put right ([ReplaceEngine.recover]). */
    suspend fun recoverOnce() {
        if (recoveredFlag.get()) return
        // Set after the work, not before: a screen that is cancelled first must not skip the recovery for the whole process.
        val fixed = withContext(Dispatchers.IO) { runCatching { engine.recover() } }.onSuccess { recoveredFlag.set(true) }.getOrDefault(0)
        if (fixed > 0) Log.w(TAG, "recoverOnce: put $fixed interrupted writes right")
        sweepLater()
    }

    /**
     * [plan]'s dates into the files ([DateSaveMode.WRITE_FILE]) or into new copies ([DateSaveMode.COPY]) by [FileDates].
     * Then the dates kept in Photos follow: a file that now carries its date loses its Photos-only date; one Android
     * would not take the date for keeps it in Photos; a copy of a type that keeps no date here gets it in Photos.
     */
    suspend fun writeDates(plan: List<Pair<MediaItem, Long>>, mode: DateSaveMode, zone: ZoneId, stop: () -> Boolean, progress: (Int) -> Unit): DateWriteResult {
        val outcome = batched { dates.write(plan, mode, zone, stop, progress) }
        val store = DateOverrideStore.get(app)
        val cleared = if (mode == DateSaveMode.WRITE_FILE) store.reset(outcome.written) else DateChange.NONE
        val kept = if (outcome.kept.isEmpty()) DateChange.NONE else store.set(outcome.kept)
        val copyDates = if (outcome.copyDates.isEmpty()) DateChange.NONE else store.setKeys(outcome.copyDates.map { (c, ms) -> c.key to ms })
        withContext(main) { gate.changed() }
        sweepLater()
        return DateWriteResult(outcome, cleared, kept, copyDates)
    }

    /** Puts a date write back: the old values into the files, the old dates in Photos, the copies to Trash. */
    suspend fun undoDates(result: DateWriteResult, zone: ZoneId): DateUndoOutcome {
        val back = batched { dates.undo(result.outcome.undo, zone) }
        val store = DateOverrideStore.get(app)
        store.undo(result.cleared)
        store.undo(result.kept)
        store.undo(result.copyDates)
        withContext(Dispatchers.IO) { trashCopies(back.copies) }
        withContext(main) { gate.changed() }
        sweepLater()
        return back
    }

    private inline fun <T> batched(block: () -> T): T {
        batch = true
        try {
            return block()
        } finally {
            batch = false
        }
    }

    /**
     * Removes where [item] was taken: [DateSaveMode.WRITE_FILE] blanks it in the original ([LocationStrip], in place,
     * every other byte kept) by the replace protocol, with Undo for an hour; [DateSaveMode.COPY] adds a copy without it.
     * The photo stays locked ([PhotoWriteLocks]) from the read to the end of the write, so a turn or another write cannot slip in between
     * and be written over by bytes that were cut from the photo as it was before.
     */
    suspend fun removeLocation(item: MediaItem, mode: DateSaveMode): LocationOutcome =
        PhotoWriteLocks.withLock(item.id) { removeLocationLocked(item, mode) }.also { sweepLater() }

    private suspend fun removeLocationLocked(item: MediaItem, mode: DateSaveMode): LocationOutcome = withContext(Dispatchers.IO) {
        val temp = File(app.cacheDir, "location-${System.nanoTime()}")
        try {
            if (!canReadLocation) return@withContext LocationOutcome.Failed(ReplaceProblem.LOCATION_HIDDEN)
            phone.copyOriginalOrProblem(item, temp)?.let { return@withContext LocationOutcome.Failed(it) }
            val basedOn = Fingerprint.of(temp)
            val length = temp.length()
            when (val plan = FileSource(temp).use { LocationStrip.plan(it) }) {
                StripPlan.Clean -> return@withContext LocationOutcome.NoneFound
                is StripPlan.Unsupported -> return@withContext LocationOutcome.Unsupported
                is StripPlan.Strip -> applyPatches(temp, plan.patches)
            }
            if (temp.length() != length || !FileSource(temp).use { LocationStrip.isClean(it) }) return@withContext LocationOutcome.Failed(null)
            if (mode == DateSaveMode.COPY) {
                val copy = insert(item, temp, CopyNames.copy(item.name), item.fileDateMs) ?: return@withContext LocationOutcome.Failed(null)
                withContext(main) { gate.changed() }
                return@withContext LocationOutcome.Copied(copy)
            }
            // Made from the bytes just read: refused when an unfinished write of the photo was put right in between (the bytes are stale).
            when (val r = engine.replace(item, temp, keep = true, basedOn = basedOn)) {
                is ReplaceOutcome.Replaced -> LocationOutcome.Removed(r.undoable)
                ReplaceOutcome.Declined, ReplaceOutcome.NeedsAccess -> LocationOutcome.Declined
                is ReplaceOutcome.Failed -> LocationOutcome.Failed(r.problem)
            }
        } finally {
            temp.delete()
        }
    }

    /** Moves copies this app made to Trash (they are its own: no dialog). */
    suspend fun trashCopies(copies: List<NewCopy>) = withContext(Dispatchers.IO) {
        if (copies.isNotEmpty()) InAppTrash.sent(app)
        for (c in copies) {
            runCatching { resolver.update(uriOf(c.id, c.isVideo), ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }, null, null) }
                .onFailure { Log.w(TAG, "trashCopies: could not move ${c.id} to Trash", it) }
        }
        withContext(main) { gate.changed() }
    }

    private fun uriOf(id: Long, video: Boolean): Uri =
        ContentUris.withAppendedId(if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    /** The original's bytes when the app may read location (else Android hands out a copy with the GPS blanked). */
    private fun readUri(item: MediaItem): Uri = if (canReadLocation) MediaStore.setRequireOriginal(item.uri) else item.uri

    private fun collectionOf(item: MediaItem): Uri =
        if (item.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    /** [file] as a new item next to [item] (or in Pictures/ or Movies/ when its folder will not take it). */
    private fun insert(item: MediaItem, file: File, name: String, takenMs: Long, durable: Boolean = false): NewCopy? {
        val fallback = if (item.isVideo) "Movies/" else "Pictures/"
        val uri = LibraryCopies.insert(app, collectionOf(item), name, item.mime, listOf(item.relativePath, fallback), takenMs, file, durable) ?: return null
        // The row is in the library: a query that fails now must not look like a copy that was not made (it would be made again).
        val (stored, path) = runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH), null, null)
                ?.use { c -> if (c.moveToFirst()) (c.getString(0) ?: name) to (c.getString(1) ?: item.relativePath) else null }
        }.getOrNull() ?: (name to item.relativePath)
        return NewCopy(ContentUris.parseId(uri), item.isVideo, stored, path, file.length())
    }

    private fun opens(file: File, mime: String, video: Boolean): Boolean = try {
        if (video || mime.startsWith("video/")) {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(file.path)
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) != null
                } finally {
                    release()
                }
            }
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, o)
            o.outWidth > 0 && o.outHeight > 0
        }
    } catch (_: Exception) {
        false
    }

    /** MediaStore and the decoders for [ReplaceEngine]. */
    private inner class Phone : OriginalPort {
        override val canManage: Boolean get() = gate.canManage
        override val canReadLocation: Boolean get() = this@OriginalWrites.canReadLocation

        override fun copyOriginal(item: MediaItem, to: File): Boolean =
            resolver.openInputStream(readUri(item))?.use { input -> FileOutputStream(to).use { out -> input.copyTo(out, BUFFER); out.fd.sync() } } != null

        override fun fingerprint(item: MediaItem): Fingerprint? = try {
            resolver.openInputStream(readUri(item))?.use(Fingerprint::of)
        } catch (_: Exception) {
            null
        }

        override fun read(item: MediaItem): java.io.InputStream? = resolver.openInputStream(readUri(item))

        override fun overwrite(item: MediaItem, from: File) {
            // The source is opened first and opening for writing is where a missing permission throws: both before anything is truncated.
            from.inputStream().use { input ->
                val pfd = resolver.openFileDescriptor(item.uri, "wt") ?: throw java.io.IOException("OriginalWrites.overwrite: no descriptor for ${item.id}")
                pfd.use {
                    FileOutputStream(it.fileDescriptor).use { out ->
                        input.copyTo(out, BUFFER)
                        out.flush()
                        out.fd.sync()
                    }
                }
            }
        }

        override suspend fun ask(items: List<MediaItem>): Boolean? = gate.ask(items)

        override fun decodes(file: File, mime: String): Boolean = opens(file, mime, video = false)

        override fun originalDecodes(item: MediaItem): Boolean = try {
            if (item.isVideo) {
                resolver.openFileDescriptor(item.uri, "r")?.use { pfd ->
                    MediaMetadataRetriever().run {
                        try {
                            setDataSource(pfd.fileDescriptor)
                            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) != null
                        } finally {
                            release()
                        }
                    }
                } == true
            } else {
                resolver.openInputStream(item.uri)?.use { input ->
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(input, null, o)
                    o.outWidth > 0 && o.outHeight > 0
                } == true
            }
        } catch (_: Exception) {
            false
        }

        override fun freeBytes(): Long = app.noBackupFilesDir.usableSpace

        override fun saveAsCopy(item: MediaItem, file: File, name: String): Boolean =
            // The backup this copy stands in for is deleted on a true: written through to storage, counted, and read back from the library.
            VerifiedCopy.save(
                file,
                insert = { insert(item, file, name, 0L, durable = true) },
                readBack = { copy ->
                    val uri = uriOf(copy.id, copy.isVideo)
                    resolver.openInputStream(if (canReadLocation) MediaStore.setRequireOriginal(uri) else uri)?.use(Fingerprint::of)
                },
                remove = { copy ->
                    Log.w(TAG, "saveAsCopy: the copy did not read back equal, so it was removed and the backup stays")
                    resolver.delete(uriOf(copy.id, copy.isVideo), null, null)
                },
            )

        override fun changed(item: MediaItem) {
            // The uri stays: new thumbnail keys, and the old pictures leave memory. Then the library reads the row again
            // (once at the end of a selection's date write).
            val reload = !batch
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                ThumbVersions.replaced(SingletonImageLoader.get(app).memoryCache, item.uri.toString())
                if (reload) gate.changed()
            }
        }
    }

    /** ExifInterface and MediaStore for [FileDates]. */
    private inner class Dates : DatePort {
        override val canManage: Boolean get() = gate.canManage

        override suspend fun ask(items: List<MediaItem>): Boolean? = gate.ask(items)

        override fun temp(): File = File(app.cacheDir, "date-write-${System.nanoTime()}")

        override fun copyOriginal(item: MediaItem, to: File): Boolean = phone.copyOriginal(item, to)

        override fun readTags(file: File): Map<String, String> = try {
            val exif = ExifInterface(file)
            ExifDateTags.ALL.mapNotNull { tag -> exif.getAttribute(tag)?.let { tag to it } }.toMap()
        } catch (_: Exception) {
            emptyMap()
        }

        override fun rewriteTags(file: File, tags: Map<String, String?>): Boolean = try {
            ExifInterface(file).apply {
                for ((tag, value) in tags) setAttribute(tag, value)
                saveAttributes()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "rewriteTags: ${e.javaClass.simpleName}", e)
            false
        }

        override fun pixelKey(file: File, mime: String): String? =
            if (mime.equals("image/jpeg", true) || mime.equals("image/jpg", true)) FileSource(file).use { JpegOrientation.pixelHash(it) } else null

        override suspend fun replace(item: MediaItem, file: File, basedOn: Fingerprint): ReplaceOutcome =
            engine.replace(item, file, keep = false, ask = false, basedOn = basedOn)

        override fun dateTaken(item: MediaItem): Long? =
            resolver.query(item.uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }

        override fun setDateTaken(item: MediaItem, ms: Long?): Boolean {
            val values = ContentValues().apply { if (ms == null) putNull(MediaStore.MediaColumns.DATE_TAKEN) else put(MediaStore.MediaColumns.DATE_TAKEN, ms) }
            resolver.update(item.uri, values, null, null)
            // Android may take the row's other columns and leave this one: only what reads back counts.
            return dateTaken(item) == ms
        }

        override fun insertCopy(item: MediaItem, file: File, name: String, ms: Long): NewCopy? = insert(item, file, name, ms)
    }

    companion object {
        private const val TAG = "OriginalWrites"
        private const val BUFFER = 256 * 1024
        private val recovered = AtomicBoolean(false)

        /** The hour timer for the first kept backup that expires, and its job. Off the caller's thread (it may be the main one): the notes are read from disk. */
        private fun armExpiry(context: Context, folder: OriginalBackups) {
            expiryScope.launch { if (expiry.arm(folder)) OriginalsExpiryWorker.schedule(context, folder) }
        }

        /** Waits out the hour of each kept backup; the work is a few file reads, and it is lost with the process (the next start sweeps). */
        private val expiryScope = ExpirySweeper.processScope()
        private val expiry = ExpirySweeper(expiryScope)
    }
}

/** The shell's [MediaActions], which outlives every screen: an Undo after its screen closed asks through it. */
internal object ShellActions {
    @Suppress("StaticFieldLeak") // set while the shell is composed and cleared in its onDispose (rememberMediaActions), so it never outlives the Activity
    @Volatile
    var current: MediaActions? = null
}
