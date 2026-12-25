package com.markfoundry.gallery.ui.privacy

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import com.markfoundry.gallery.domain.CopyNote

/**
 * "The copy is in <folder> and is not blurred", with "Blur that folder too" (docs/PRIVATE-BLUR.md). The action marks the
 * folder the copy landed in; marking only hides, so it asks no lock. Replaces any message on screen.
 */
suspend fun SnackbarHostState.showCopyNote(note: CopyNote, blur: PrivateBlur = PrivateBlur.global) {
    currentSnackbarData?.dismiss()
    val result = showSnackbar(note.message, actionLabel = CopyNote.ACTION, duration = SnackbarDuration.Long)
    if (result == SnackbarResult.ActionPerformed) blur.setBlurred(note.folderKey, true)
}
