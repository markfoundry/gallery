package com.markfoundry.gallery.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Moved N to Trash" with Undo. Without media management the trash goes through a system dialog the
 * user can cancel, so the snackbar waits until the items have really left the library and says
 * nothing if they never do. Undo restores them (again through a dialog when the app has no access).
 */
@Stable
class TrashUndo internal constructor(
    private val host: SnackbarHostState,
    private val scope: CoroutineScope,
    private val actions: () -> MediaActions,
    private val library: () -> List<MediaItem>?,
) {
    private var job: Job? = null

    fun onTrashed(items: List<MediaItem>) {
        if (items.isEmpty()) return
        job?.cancel()
        job = scope.launch {
            val ids = items.mapTo(HashSet(items.size)) { it.id }
            withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                snapshotFlow { library() }.first { list -> list != null && list.none { it.id in ids } }
            } ?: return@launch
            host.currentSnackbarData?.dismiss()
            val result = host.showSnackbar(
                message = "Moved ${items.size} to Trash",
                actionLabel = "Undo",
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) actions().restore(items)
        }
    }

    private companion object {
        /** Long enough for the system confirmation dialog. */
        const val CONFIRM_TIMEOUT_MS = 60_000L
    }
}

/** [library] must read snapshot state (for example a collected StateFlow) so the wait sees the reload. */
@Composable
fun rememberTrashUndo(host: SnackbarHostState, actions: MediaActions, library: () -> List<MediaItem>?): TrashUndo {
    val scope = rememberCoroutineScope()
    val latestActions = rememberUpdatedState(actions)
    val latestLibrary = rememberUpdatedState(library)
    return remember(host, scope) { TrashUndo(host, scope, { latestActions.value }, { latestLibrary.value() }) }
}
