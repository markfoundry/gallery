package com.markfoundry.gallery.ui.backup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.backup.selected.AskPlan
import com.markfoundry.gallery.backup.selected.SelectedBackups
import com.markfoundry.gallery.backup.selected.SelectedText
import com.markfoundry.gallery.backup.selected.Sorted
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Back up" for chosen items, for every screen (one per shell, read through [LocalBackUpSelected]): the selection bar's More menu and the viewer's
 * menu call [invoke]. It asks nothing but, once, whether a bucket's selection may use mobile data ([BackUpSelectedDialogs]), and answers with one
 * line in the shell's snackbar and a way to the Back up page. The rules are [SelectedBackups.ask]'s.
 */
class BackUpSelected internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val library: () -> List<MediaItem>,
    private val messages: SnackbarHostState,
    private val openBackup: () -> Unit,
    private val needsNotificationAsk: () -> Boolean,
    private val askNotifications: () -> Unit,
) {
    /** The selection the mobile data question is up for. */
    internal var asking by mutableStateOf<Asking?>(null)

    internal class Asking(val chosen: List<MediaItem>, val covered: (MediaItem) -> Boolean, val sorted: Sorted)

    /** What waits for the answer to Android's question about notifications. */
    private var afterNotifications: (() -> Unit)? = null

    /**
     * Backs up exactly [chosen]. [covered]: the item is blurred and not shown now (the grid's rule by default; the viewer, which offers this only on
     * a page it shows, says none is).
     */
    operator fun invoke(chosen: List<MediaItem>, covered: (MediaItem) -> Boolean = PrivateBlur.current::isBlurred) {
        if (chosen.isEmpty()) return
        ask(chosen, covered, mobileData = null)
    }

    /** The app came to the front: a set that waits with no work queued is started again, unless the user stopped it ([SelectedBackups.onAppOpened]). */
    fun onAppOpened() {
        scope.launch(Dispatchers.IO) { SelectedBackups.onAppOpened(context) }
    }

    internal fun answerMobileData(use: Boolean) {
        val a = asking ?: return
        asking = null
        ask(a.chosen, a.covered, mobileData = use)
    }

    internal fun notificationsAnswered() {
        afterNotifications?.invoke()
        afterNotifications = null
    }

    private fun ask(chosen: List<MediaItem>, covered: (MediaItem) -> Boolean, mobileData: Boolean?) {
        // The run's notification is asked for once, as "Back up now" asks; the backup goes on whatever the answer is.
        if (needsNotificationAsk()) {
            afterNotifications = { start(chosen, covered, mobileData) }
            askNotifications()
        } else {
            start(chosen, covered, mobileData)
        }
    }

    private fun start(chosen: List<MediaItem>, covered: (MediaItem) -> Boolean, mobileData: Boolean?) {
        scope.launch {
            val all = library()
            val answer = withContext(Dispatchers.IO) { SelectedBackups.ask(context, chosen, all, covered, mobileData) }
            when (val plan = answer.plan) {
                AskPlan.NoDestination -> say(SelectedText.NO_DESTINATION, open = true)
                AskPlan.PhoneFull -> say(SelectedText.NO_ROOM)
                AskPlan.CannotRun -> say(SelectedText.CANNOT_RUN)
                AskPlan.Restoring -> say(BackupPageText.RESTORING)
                AskPlan.VaultFirst -> say(BackupMessages.VAULT_FIRST)
                is AskPlan.NothingToDo -> say(SelectedText.nothing(plan.sorted))
                is AskPlan.MobileData -> asking = Asking(chosen, covered, plan.sorted)
                is AskPlan.Go -> say(SelectedText.started(plan), open = true)
            }
        }
    }

    private suspend fun say(text: String, open: Boolean = false) {
        messages.currentSnackbarData?.dismiss()
        val r = messages.showSnackbar(text, if (open) SelectedText.OPEN else null, duration = if (open) SnackbarDuration.Long else SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) openBackup()
    }
}

/** Null in previews and on screens outside the shell: "Back up" is then left out of their menus. */
val LocalBackUpSelected = staticCompositionLocalOf<BackUpSelected?> { null }

@Composable
fun rememberBackUpSelected(vm: LibraryViewModel, messages: SnackbarHostState, onOpenBackup: () -> Unit): BackUpSelected {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val open = rememberUpdatedState(onOpenBackup)
    // Whether a restore goes is known only once its queue was read (after a restart of the app's process too).
    LaunchedEffect(context) { RestoreScheduler.refreshSoon(context) }
    // The launcher is made before the host it answers to.
    val made = remember { arrayOfNulls<BackUpSelected>(1) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { made[0]?.notificationsAnswered() }
    return remember(context, messages, vm) {
        val app = context.applicationContext
        BackUpSelected(
            context = app,
            scope = scope,
            library = { vm.items.value.orEmpty() },
            messages = messages,
            openBackup = { open.value() },
            needsNotificationAsk = {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            },
            askNotifications = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) },
        )
    }.also { made[0] = it }
}

/** The one question of "Back up" for a selection: mobile data, with the size in words. Dismissing it backs up nothing. */
@Composable
fun BackUpSelectedDialogs(host: BackUpSelected) {
    val asking = host.asking ?: return
    AlertDialog(
        onDismissRequest = { host.asking = null },
        title = { Text(SelectedText.MOBILE_TITLE) },
        text = { Text(SelectedText.mobileBody(asking.sorted)) },
        confirmButton = { TextButton(onClick = { host.answerMobileData(true) }) { Text(dotCase(SelectedText.MOBILE_YES)) } },
        dismissButton = { TextButton(onClick = { host.answerMobileData(false) }) { Text(dotCase(SelectedText.MOBILE_NO)) } },
    )
}
