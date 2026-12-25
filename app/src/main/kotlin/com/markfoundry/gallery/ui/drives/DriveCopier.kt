package com.markfoundry.gallery.ui.drives

import android.content.Context
import android.provider.MediaStore
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.data.drive.DriveCopy
import com.markfoundry.gallery.data.drive.DriveEntry
import com.markfoundry.gallery.data.drive.DriveSource
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

/** How a "Copy to phone" ended: what was copied, what was already on the phone, what failed, and whether it was stopped. */
data class CopyOutcome(val copied: Int, val skipped: Int, val failed: Int, val folder: String, val stopped: Boolean)

/** What a copy has done so far, kept where the job can read it even when the copy was cancelled before it could say. */
class CopyTally {
    @Volatile var copied = 0
    @Volatile var skipped = 0
    @Volatile var failed = 0

    fun outcome(folder: String, stopped: Boolean) = CopyOutcome(copied, skipped, failed, folder, stopped)
}

/** The phone's side of a copy: what is on it already, and writing a photo or video into its library. */
interface PhoneLibrary {
    /** What this phone's own storage holds in the folders a copy of [folderName] would go to. */
    fun onPhone(folderName: String): List<DriveCopy.PhoneFile>

    /** Writes [entry] into the library, trying [folders] in order; false when it could not be. [source] opens a fresh stream each call (null: unreadable). */
    fun insert(entry: DriveEntry, folders: List<String>, source: () -> InputStream?): Boolean
}

/**
 * "Copy to phone": each selected photo or video is read from the drive and written into the library through the
 * app's publish path (hidden until complete, removed if it fails), one at a time, into `Pictures/<folder>/`. Nothing
 * on the drive is changed. A file already there with the same name and size is skipped.
 */
object DriveCopier {
    private const val TAG = "DriveCopier"

    suspend fun run(
        context: Context,
        tree: String,
        folderName: String,
        selected: List<DriveEntry>,
        stopped: () -> Boolean,
        progress: (done: Int, total: Int) -> Unit,
        tally: CopyTally = CopyTally(),
    ): CopyOutcome = copy(
        AndroidPhone(context),
        { entry -> context.contentResolver.openInputStream(DriveSource.documentUri(tree, entry.docId)) },
        folderName, selected, stopped, progress, tally,
    )

    /** [open] reads one file of the drive (null: it cannot be read); [tally] is updated as each file is done. */
    suspend fun copy(
        phone: PhoneLibrary,
        open: (DriveEntry) -> InputStream?,
        folderName: String,
        selected: List<DriveEntry>,
        stopped: () -> Boolean,
        progress: (done: Int, total: Int) -> Unit,
        tally: CopyTally = CopyTally(),
    ): CopyOutcome = withContext(Dispatchers.IO) {
        val job = coroutineContext[Job]
        val cancelled = { stopped() || job?.isActive == false }
        val plan = DriveCopy.plan(selected, folderName, phone.onPhone(folderName))
        tally.skipped = plan.alreadyHere
        val folder = DriveCopy.phoneFolder("Pictures", folderName)
        var stop = false
        for ((i, entry) in plan.toCopy.withIndex()) {
            if (cancelled()) {
                stop = true
                break
            }
            progress(i, plan.toCopy.size)
            val inserted = phone.insert(entry, DriveCopy.foldersFor(entry, folderName)) { open(entry)?.let { Interruptible(it, cancelled) } }
            when {
                inserted -> tally.copied++
                cancelled() -> {
                    stop = true
                    break
                }
                else -> {
                    Log.w(TAG, "copy: could not copy one file from the drive")
                    tally.failed++
                }
            }
        }
        progress(tally.copied + tally.failed, plan.toCopy.size)
        tally.outcome(folder, stop)
    }

    /** A stream that fails the moment the copy is stopped, so a big video does not run on after "Cancel". */
    private class Interruptible(input: InputStream, private val cancelled: () -> Boolean) : FilterInputStream(input) {
        override fun read(): Int = check { super.read() }

        override fun read(b: ByteArray, off: Int, len: Int): Int = check { super.read(b, off, len) }

        private inline fun check(read: () -> Int): Int {
            if (cancelled()) throw IOException("copy stopped")
            return read()
        }
    }
}

/** [PhoneLibrary] on this phone: MediaStore's primary volume. */
private class AndroidPhone(private val context: Context) : PhoneLibrary {
    /**
     * What this phone's own storage already holds in the folders a copy would go to. Asked of MediaStore's primary volume
     * only: a folder of the same name on a memory card is another volume's, and is not "already on this phone".
     */
    override fun onPhone(folderName: String): List<DriveCopy.PhoneFile> {
        val folders = DriveCopy.existingFolders(folderName)
        val where = folders.joinToString(" OR ") { "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? ESCAPE '\\'" }
        val out = ArrayList<DriveCopy.PhoneFile>()
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
                where,
                folders.map(DriveCopy::likeEscaped).toTypedArray(),
                null,
            )?.use { c ->
                while (c.moveToNext()) out += DriveCopy.PhoneFile(c.getString(0).orEmpty(), c.getString(1).orEmpty(), c.getLong(2))
            }
        } catch (e: Exception) {
            Log.w("DriveCopier", "onPhone: could not look at what is there already, ${e.javaClass.simpleName}")
        }
        return out
    }

    override fun insert(entry: DriveEntry, folders: List<String>, source: () -> InputStream?): Boolean =
        LibraryCopies.insertFrom(
            context,
            // The phone's own storage, said outright: a card in the phone is another volume, and the default may pick it.
            if (entry.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            entry.name,
            DriveCopy.mimeOf(entry),
            folders,
            takenMs = 0,
            source = source,
            expectedBytes = entry.sizeBytes,
        ) != null
}
