package com.markfoundry.gallery.ui.drives

import android.content.Context
import android.provider.MediaStore
import android.util.Log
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
    ): CopyOutcome = withContext(Dispatchers.IO) {
        val job = coroutineContext[Job]
        val cancelled = { stopped() || job?.isActive == false }
        val plan = DriveCopy.plan(selected, folderName, onThisPhone(context, folderName))
        val folder = DriveCopy.phoneFolder("Pictures", folderName)
        var copied = 0
        var failed = 0
        var stop = false
        for ((i, entry) in plan.toCopy.withIndex()) {
            if (cancelled()) {
                stop = true
                break
            }
            progress(i, plan.toCopy.size)
            val uri = DriveSource.documentUri(tree, entry.docId)
            val inserted = LibraryCopies.insertFrom(
                context,
                // The phone's own storage, said outright: a card in the phone is another volume, and the default may pick it.
                if (entry.isVideo) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                entry.name,
                DriveCopy.mimeOf(entry),
                DriveCopy.foldersFor(entry, folderName),
                takenMs = 0,
                source = { context.contentResolver.openInputStream(uri)?.let { Interruptible(it, cancelled) } },
                expectedBytes = entry.sizeBytes,
            )
            when {
                inserted != null -> copied++
                cancelled() -> {
                    stop = true
                    break
                }
                else -> {
                    Log.w(TAG, "run: could not copy one file from the drive")
                    failed++
                }
            }
        }
        progress(copied + failed, plan.toCopy.size)
        CopyOutcome(copied, plan.alreadyHere, failed, folder, stop)
    }

    /**
     * What this phone's own storage already holds in the folders a copy would go to. Asked of MediaStore's primary volume
     * only: a folder of the same name on a memory card is another volume's, and is not "already on this phone".
     */
    private fun onThisPhone(context: Context, folderName: String): List<DriveCopy.PhoneFile> {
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
            Log.w(TAG, "onThisPhone: could not look at what is there already, ${e.javaClass.simpleName}")
        }
        return out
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
