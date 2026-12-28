package com.markfoundry.gallery.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Moved 1 item to Trash", "Moved 3 items to Trash" (design 5.6). */
fun trashMessage(count: Int): String = if (count == 1) "Moved 1 item to Trash" else "Moved $count items to Trash"

/** "Added to Favourites" / "Removed from Favourites". */
fun favoriteMessage(favorite: Boolean): String = if (favorite) "Added to Favourites" else "Removed from Favourites"

/**
 * The snackbars that follow a change from a selection. Without media management a change goes through a system
 * dialog the user can cancel, so each snackbar waits until the library really shows the change and says nothing if
 * it never does (design 5.46: the system confirm is the confirmation). Trash offers Undo for 6 s, which restores the
 * items (again through a dialog when the app has no access); favourites say so for 4 s.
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
        val ids = items.mapTo(HashSet(items.size)) { it.id }
        announce({ list -> list.none { it.id in ids } }, trashMessage(items.size), "Undo", WITH_ACTION_MS) {
            actions().restore(items)
        }
    }

    fun onFavorite(items: List<MediaItem>, favorite: Boolean) {
        if (items.isEmpty()) return
        val ids = items.mapTo(HashSet(items.size)) { it.id }
        announce({ list -> list.none { it.id in ids && it.favorite != favorite } }, favoriteMessage(favorite), null, PLAIN_MS) {}
    }

    private fun announce(landed: (List<MediaItem>) -> Boolean, message: String, action: String?, ms: Long, onAction: () -> Unit) {
        job?.cancel()
        job = scope.launch {
            withTimeoutOrNull(CONFIRM_TIMEOUT_MS) {
                snapshotFlow { library() }.first { list -> list != null && landed(list) }
            } ?: return@launch
            host.currentSnackbarData?.dismiss()
            if (host.showFor(message, action, ms) == SnackbarResult.ActionPerformed) onAction()
        }
    }

    private companion object {
        /** Long enough for the system confirmation dialog. */
        const val CONFIRM_TIMEOUT_MS = 60_000L

        /** Design 5.46: 4 s without an action, 6 s with one. */
        const val PLAIN_MS = 4_000L
        const val WITH_ACTION_MS = 6_000L
    }
}

/** Material's durations are 4 s and 10 s; the design wants 6 s with an action, so time it here. */
private suspend fun SnackbarHostState.showFor(message: String, action: String?, ms: Long): SnackbarResult = coroutineScope {
    val timer = launch {
        delay(ms)
        currentSnackbarData?.takeIf { it.visuals.message == message }?.dismiss()
    }
    try {
        showSnackbar(message = message, actionLabel = action, duration = SnackbarDuration.Indefinite)
    } finally {
        timer.cancel()
    }
}

/**
 * [library] is Compose state (what `collectAsStateWithLifecycle()` returns, or `rememberUpdatedState(list)`), because the wait is a
 * `snapshotFlow` that wakes only when a state it read changes. A plain `StateFlow.value` read is not a [State], so it does not compile.
 */
@Composable
fun rememberTrashUndo(host: SnackbarHostState, actions: MediaActions, library: State<List<MediaItem>?>): TrashUndo {
    val scope = rememberCoroutineScope()
    val latestActions = rememberUpdatedState(actions)
    return remember(host, scope, library) { TrashUndo(host, scope, { latestActions.value }, { library.value }) }
}
