package com.markfoundry.gallery.ui.editor

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The shell's side of a finished save (5.11): after going back to the viewer, show "Saved as a copy" with "View",
 * which opens the copy ([onView]). Six seconds with an action (5.46), then it goes by itself.
 */
suspend fun SnackbarHostState.showSavedCopy(onView: () -> Unit) {
    val result = coroutineScope {
        val timeout = launch {
            delay(SAVED_MS)
            currentSnackbarData?.takeIf { it.visuals.message == EditorCopy.SAVED }?.dismiss()
        }
        showSnackbar(EditorCopy.SAVED, actionLabel = EditorCopy.VIEW, duration = SnackbarDuration.Indefinite).also { timeout.cancel() }
    }
    if (result == SnackbarResult.ActionPerformed) onView()
}

private const val SAVED_MS = 6_000L
