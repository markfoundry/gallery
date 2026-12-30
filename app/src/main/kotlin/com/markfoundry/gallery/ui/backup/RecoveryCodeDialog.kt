package com.markfoundry.gallery.ui.backup

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.SavedCode
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.vault.SensitiveClip
import com.markfoundry.gallery.vault.android.VaultSecureWindow
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The recovery code again, after the screen lock was confirmed: with the details a new phone needs, and Save as a file and Print for the recovery sheet. It is read
 * from the sealed file only now and not kept. It closes when the app leaves the front ([CodeViewGuard]), so a phone put down or handed over does not open on the code.
 */
@Composable
internal fun RecoveryCodeDialog(cloud: CloudConfig, onDismiss: () -> Unit) {
    // The activity's window is protected (recent apps), and the dialog is a window of its own: it is secure too.
    VaultSecureWindow()
    val context = LocalContext.current
    val activity = LocalActivity.current
    val guard = remember { CodeViewGuard(SystemClock::elapsedRealtime) }
    CloseWhenAppLeaves(guard, onDismiss)
    // Until the read ends nothing is said about the code: "not on this phone" is only for a read that found none.
    var unusable by remember { mutableStateOf(false) }
    var read by remember { mutableStateOf(false) }
    // Only the code is wanted (the master key that comes with it is zeroed on the way), and the code's own bytes go when the dialog does.
    val code by produceState<CloudCode?>(null) {
        value = withContext(Dispatchers.IO) { SavedCode.read(context) }
        // No code read: lost, or a format layer that cannot read it (then it is still there, and the words say so).
        if (value == null) unusable = withContext(Dispatchers.IO) { !CloudSession.phoneRepository(context).formatUsable() }
        read = true
    }
    DisposableEffect(Unit) { onDispose { code?.wipe() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(CloudText.SHOW_CODE_TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                val c = code
                if (c == null) {
                    Text(
                        when {
                            !read -> "Opening the saved code."
                            unusable -> CloudText.FORMAT_UNAVAILABLE_TITLE + ". " + CloudText.FORMAT_UNAVAILABLE_BODY
                            else -> "The code is not on this phone any more. Use the copy you wrote down."
                        },
                    )
                } else {
                    Text(c.text, style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace))
                    for ((name, value) in CloudText.detailLines(cloud)) Text("$name: $value", style = MaterialTheme.typography.bodySmall)
                    RecoverySheetActions(c, cloud, guard)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = code?.let { c -> { TextButton(onClick = { SensitiveClip.copy(context, activity, "Recovery code", c.text) }) { Text("Copy") } } },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}
