package com.markfoundry.gallery.ui.viewer.cutout

import android.content.Context
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BlurredCopies
import com.markfoundry.gallery.domain.CopyNote
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What happens to a finished cut-out PNG: the system share sheet, a new copy in the library, the clipboard, and what the person is told
 * about each. One place for the Cut out screen and for the lift's action row, so a copy saved from either one follows the same rules
 * (a photo of a blurred folder gets its copy in that folder, and a note when it could not).
 */
internal class CutoutOutputs(
    private val context: Context,
    private val item: MediaItem,
    /** A line for the snackbar. */
    private val say: (String) -> Unit,
    /** The library has a new item (after Save): the shell should read it again. */
    private val libraryChanged: () -> Unit,
    /** The saved copy landed in a folder that is not blurred although the photo's is (blurfix2). */
    private val sayCopyNote: (CopyNote) -> Unit,
) {
    /** A line for the snackbar (a failure the caller found out about itself). */
    fun tell(text: String) = say(text)

    /** Opens the share sheet with [file]; the person is told if no sheet could open. Always true: the file was made. */
    fun share(file: File): Boolean {
        if (!CutoutExport.share(context, file)) say(CutoutText.COULD_NOT_SHARE)
        return true
    }

    /** Saves [file] as a new PNG in the library. False when it could not be saved. */
    suspend fun save(file: File): Boolean {
        val saved = withContext(Dispatchers.IO) { CutoutExport.saveToLibrary(context, item, file) }
        if (saved != null) {
            val note = BlurredCopies.note(item, saved.path, PrivateBlur.current)
            if (note != null) sayCopyNote(note) else say(CutoutText.SAVED)
            libraryChanged()
        } else {
            say(CutoutText.COULD_NOT_SAVE)
        }
        return saved != null
    }

    /** Puts [file] on the clipboard. False when the clipboard refused it. */
    fun copy(file: File): Boolean {
        val copied = CutoutExport.copy(context, file)
        say(if (copied) CutoutText.COPIED else CutoutText.COULD_NOT_COPY)
        return copied
    }
}
