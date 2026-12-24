package com.markfoundry.gallery.actions

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Where [MediaActions] shows a long action (design 5.6: more than 50 items): a snackbar whose line counts up
 * ("Moving 120 of 300 to Trash") with Cancel, then how it ended ("Moved 120 of 300 items to Trash" + Undo). It uses
 * the shell's snackbar host, so it shows over any screen, the viewer included.
 */
@Stable
class ActionStatus internal constructor(private val host: SnackbarHostState, private val scope: CoroutineScope) {
    private var current by mutableStateOf<ActionProgress?>(null)
    private var shown: Job? = null

    fun progress(progress: ActionProgress?) {
        current = progress
        if (progress == null) {
            shown?.cancel()
            shown = null
            return
        }
        if (shown?.isActive == true) return
        shown = scope.launch {
            host.currentSnackbarData?.dismiss()
            if (host.showSnackbar(Live()) == SnackbarResult.ActionPerformed) current?.cancel?.invoke()
        }
    }

    fun message(text: String, action: String? = null, onAction: () -> Unit = {}) {
        scope.launch {
            host.currentSnackbarData?.dismiss()
            val result = host.showSnackbar(text, action, duration = if (action != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) onAction()
        }
    }

    /** The progress snackbar: its text reads the live count, so it updates without being shown again. */
    private inner class Live : SnackbarVisuals {
        override val message: String get() = current?.text.orEmpty()
        override val actionLabel: String = CANCEL
        override val withDismissAction: Boolean = false
        override val duration: SnackbarDuration = SnackbarDuration.Indefinite
    }

    companion object {
        const val CANCEL = "Cancel"
        const val UNDO = "Undo"

        /** The shell's status, for MediaActions made on screens that have no host of their own. */
        @Volatile
        internal var shared: ActionStatus? = null
    }
}

/** The status for [host]; while in composition it is also the app's shared one ([ActionStatus.shared]). */
@Composable
internal fun rememberSharedActionStatus(host: SnackbarHostState): ActionStatus {
    val scope = rememberCoroutineScope()
    val status = remember(host, scope) { ActionStatus(host, scope) }
    DisposableEffect(status) {
        ActionStatus.shared = status
        onDispose { if (ActionStatus.shared === status) ActionStatus.shared = null }
    }
    return status
}
