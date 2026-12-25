package com.markfoundry.gallery.ui.drives

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import com.markfoundry.gallery.actions.LibraryCopies
import com.markfoundry.gallery.data.MediaItem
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
        library: List<MediaItem>,
        stopped: () -> Boolean,
        progress: (done: Int, total: Int) -> Unit,
    ): CopyOutcome = withContext(Dispatchers.IO) {
        val job = coroutineContext[Job]
        val cancelled = { stopped() || job?.isActive == false }
        val plan = DriveCopy.plan(selected, folderName, library)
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
                if (entry.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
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
