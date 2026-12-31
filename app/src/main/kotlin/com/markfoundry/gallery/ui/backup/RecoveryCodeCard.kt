package com.markfoundry.gallery.ui.backup

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.markfoundry.gallery.backup.cloud.SavedCode
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.android.VaultSecureWindow
import com.markfoundry.sealedbucket.backup.cloud.CloudCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The reminder on Back up photos for a bucket whose recovery code was not checked yet: it stays until the user types the code back from their own copy
 * ([CheckCodeDialog]). A new setup, or a setup of another bucket, starts it again. It holds nothing of the code.
 */
@Composable
internal fun RecoveryCodeCard(onCheck: () -> Unit, modifier: Modifier = Modifier) {
    Banner(
        text = RecoveryText.CARD_BODY,
        icon = Icons.Outlined.Key,
        tone = BannerTone.WARNING,
        actions = listOf(BannerAction(RecoveryText.CARD_ACTION, onCheck)),
        modifier = modifier,
    )
}

/**
 * Asks for the last 4 characters of the recovery code, or all of it, and compares them with the code sealed on the phone ([SavedCode.check]): read at that moment,
 * in constant time, zeroed after, and nothing about how close a wrong try was is said. It shows no code, but the user types one into it: a secure window, closed when
 * the app leaves the front. [place] is the destination the page is for ([com.markfoundry.gallery.domain.CloudConfig.target]).
 */
@Composable
internal fun CheckCodeDialog(place: String, onRight: () -> Unit, onDismiss: () -> Unit) {
    VaultSecureWindow()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    CloseWhenAppLeaves(remember { CodeViewGuard(SystemClock::elapsedRealtime) }, onDismiss)
    // Never saved with the screen's state: a rebuilt screen starts with an empty box.
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun submit() {
        busy = true
        problem = null
        scope.launch {
            val verdict = withContext(Dispatchers.IO) { SavedCode.check(context, typed, place) }
            busy = false
            when (verdict) {
                SavedCode.Verdict.Right -> onRight()
                SavedCode.Verdict.Wrong -> problem = RecoveryText.CHECK_WRONG
                SavedCode.Verdict.NoCode -> problem = RecoveryText.CHECK_NO_CODE
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(RecoveryText.CHECK_TITLE) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(RecoveryText.CHECK_BODY)
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = CloudCode.formatPartial(it) },
                    singleLine = true,
                    isError = problem != null,
                    label = { Text(RecoveryText.CHECK_FIELD) },
                    supportingText = problem?.let { text -> { Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = CodeAccess.canCheck(typed) && !busy) { Text(RecoveryText.CHECK_ACTION) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(CloudText.CANCEL) } },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
    )
}
