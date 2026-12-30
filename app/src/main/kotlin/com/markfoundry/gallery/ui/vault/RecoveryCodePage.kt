package com.markfoundry.gallery.ui.vault

import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.sp
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.sealedbucket.vault.RecoveryCode
import com.markfoundry.gallery.vault.Vault
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The recovery code, shown once (design 5.29): 8 groups of 4 in a monospace card, Copy (marked sensitive, and cleared
 * from the clipboard a minute later) and Save as file, then the last 4 characters typed back before [confirmLabel]
 * ("Create Vault") turns on. Long press the code to copy it the same way. The code is never logged or stored by the app; "Save as file" writes it only where the
 * user picks.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun RecoveryCodePage(
    code: RecoveryCode,
    vault: Vault,
    session: VaultSession,
    confirmLabel: String,
    onConfirm: (lastFour: String) -> Unit,
    modifier: Modifier = Modifier,
    /** The confirm is being written: the button stays off so a second tap cannot run it again. */
    busy: Boolean = false,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val haptics = LocalHaptics.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    var typed by remember { mutableStateOf("") }
    val matches = code.matchesLastFour(typed)
    val wrong = typed.length == RecoveryCode.GROUP_SIZE && !matches
    val pickerHold = remember(vault) { PickerHold(vault) }
    SideEffect { session.snackbarLift = AboveButton }

    // A hold left over when the page goes (the picker or the other app never came back) is dropped with it.
    DisposableEffect(pickerHold) { onDispose { pickerHold.release() } }

    fun copy() {
        pickerHold.copyingOut { SensitiveClip.copy(context, activity, "Recovery code", code.text) }
        scope.launch { session.say(VaultCopy.COPIED) }
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        pickerHold.release()
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openOutputStream(uri, "wt")?.use {
                            it.write(VaultCopy.recoveryFile(code.text, System.currentTimeMillis(), appName).toByteArray())
                        } ?: throw IOException("cannot write")
                    }.isSuccess
                }
                session.say(if (ok) VaultCopy.RECOVERY_SAVED else "Could not save the file. Try another place.")
            }
        }
    }

    Column(modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenMargin),
            verticalArrangement = Arrangement.spacedBy(Spacing.m),
        ) {
            Text(VaultCopy.RECOVERY_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            Text(VaultCopy.RECOVERY_INTRO, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Surface(
                color = containerFill(MaterialTheme.colorScheme.surfaceContainerHigh),
                shape = containerShape(GalleryShape.l),
                modifier = Modifier
                    .fillMaxWidth()
                    .dotOutlined()
                    .combinedClickable(
                        onClickLabel = null,
                        onLongClickLabel = "Copy",
                        onClick = {},
                        onLongClick = {
                            haptics.perform(HapticFeedbackType.LongPress)
                            copy()
                        },
                    )
                    // Read group by group, letters as letters ("K, 7, Q, M").
                    .clearAndSetSemantics {
                        contentDescription = "Recovery code. " + code.forSpeech().joinToString(". ")
                        customActions = listOf(CustomAccessibilityAction("Copy") { copy(); true })
                    },
            ) {
                FlowRow(
                    Modifier.padding(Spacing.cardPadding),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    val style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace, fontSize = CODE_SP.sp)
                    // Shown the way it is typed and copied: groups of four with dashes, the dash kept with the group before it.
                    code.groups.forEachIndexed { i, group -> Text(if (i < code.groups.lastIndex) "$group-" else group, style = style) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                FilledTonalButton(onClick = ::copy, modifier = Modifier.weight(1f), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Text(dotCase("Copy"), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                }
                FilledTonalButton(
                    onClick = {
                        pickerHold.take()
                        save.launch(VaultCopy.RECOVERY_FILE_NAME)
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                ) {
                    Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Text(dotCase("Save as file"), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                }
            }
            Text(VaultCopy.CLIPBOARD_NOTE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(VaultCopy.CONFIRM_LAST_FOUR, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Spacing.s))
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = RecoveryCode.normalize(it).take(RecoveryCode.GROUP_SIZE) },
                singleLine = true,
                isError = wrong,
                label = { Text("Last 4 characters") },
                supportingText = if (wrong) {
                    { Text(VaultCopy.LAST_FOUR_MISMATCH, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                } else {
                    null
                },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth().padding(bottom = Spacing.m),
            )
        }
        VaultButton(
            confirmLabel,
            onClick = { onConfirm(typed) },
            enabled = matches && !busy,
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = Spacing.screenMargin, vertical = Spacing.m),
        )
    }
}

/** The code card's monospace size (design 5.29). */
private const val CODE_SP = 20
