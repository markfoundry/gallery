package com.markfoundry.gallery.ui.vault

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.markfoundry.gallery.R
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.dot.CircularProgressIndicator
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.vault.ExportInfo
import com.markfoundry.gallery.vault.ExportSecret
import com.markfoundry.gallery.vault.PassphraseRules
import com.markfoundry.gallery.vault.VaultConfig
import com.markfoundry.gallery.vault.VaultController
import com.markfoundry.gallery.vault.VaultItem
import com.markfoundry.sealedbucket.vault.RecoveryCode
import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A chosen export file and what it says about itself (no secret needed); [info] null = not an export. */
internal data class PickedFile(val uri: Uri, val info: ExportInfo?)

/**
 * What the export page holds, kept by the open vault so "Try again" after the task page comes back to the same
 * file and mode. Memory only; [reset] clears the passphrase and secret when the page is opened anew or left.
 */
@Stable
internal class ExportForm {
    var reading by mutableStateOf(false)
    var withPhrase by mutableStateOf(false)
    var phrase by mutableStateOf("")
    var picked by mutableStateOf<PickedFile?>(null)
    var secret by mutableStateOf("")
    var secretError by mutableStateOf<String?>(null)

    /** Open the file picker as soon as the page shows (once). */
    var autoPick = false

    fun reset(importFile: Boolean) {
        reading = importFile
        autoPick = importFile
        withPhrase = false
        phrase = ""
        picked = null
        secret = ""
        secretError = null
    }
}

/**
 * Export (design 5.33): the uninstall warning first, what the file is and what opens it, when the last export was,
 * an optional passphrase, then "Choose where to save". "Import an export file" switches the page to reading one back
 * (the grid's menu opens it that way through [form]). Both run on the task page.
 */
@Composable
internal fun VaultExportPage(
    controller: VaultController,
    items: List<VaultItem>,
    config: VaultConfig,
    session: VaultSession,
    form: ExportForm,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val appName = stringResource(R.string.app_name)
    var checking by remember { mutableStateOf(false) }
    val reading = form.reading
    val withPhrase = form.withPhrase
    val phrase = form.phrase
    val phraseOk = !withPhrase || PassphraseRules.isAcceptable(phrase.toCharArray())
    val pickerHold = remember(controller) { PickerHold(controller.vault) }

    fun refused(start: VaultController.Start): Boolean {
        if (start == VaultController.Start.BUSY) scope.launch { session.say(VaultCopy.BUSY) }
        return start == VaultController.Start.BUSY
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        pickerHold.release()
        if (uri == null) return@rememberLauncherForActivityResult
        // A file that is not a good export is not left behind looking like one.
        val discard = { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
        val start = controller.export(
            open = { resolver.openOutputStream(uri, "wt") ?: throw IOException("cannot write") },
            reopen = { resolver.openInputStream(uri) ?: throw IOException("cannot read") },
            phrase = if (withPhrase) phrase.toCharArray() else null,
            onFailed = { discard() },
        )
        if (refused(start)) discard()
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerHold.release()
        if (uri == null) return@rememberLauncherForActivityResult
        form.secret = ""
        form.secretError = null
        checking = true
        scope.launch {
            val info = withContext(Dispatchers.IO) { controller.vault.exportInfo { openOrFail(resolver, uri) } }
            form.picked = PickedFile(uri, info)
            checking = false
        }
    }

    fun pickFile() {
        form.reading = true
        pickerHold.take()
        open.launch(arrayOf("*/*"))
    }

    fun addFromFile(file: PickedFile) {
        val info = file.info ?: return
        val code = RecoveryCode.parse(form.secret)
        val key = when {
            code is RecoveryCode.Parsed.Ok -> ExportSecret.Recovery(code.code)
            info.hasPassphrase -> ExportSecret.Passphrase(form.secret.toCharArray())
            else -> null
        }
        if (key == null) {
            form.secretError = "That code has a typo. Check each group of 4."
            return
        }
        refused(controller.importFile({ openOrFail(resolver, file.uri) }, key))
    }

    LaunchedEffect(Unit) {
        if (form.autoPick) {
            form.autoPick = false
            pickFile()
        }
    }
    SideEffect { session.snackbarLift = AboveButton }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars).imePadding()) {
        VaultTopRow(
            nav = ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack),
            motion = motion,
            title = if (reading) VaultCopy.IMPORT_FILE else VaultCopy.EXPORT_TITLE,
        )
        AnimatedContent(reading, transitionSpec = { motion.pushPage() }, label = "exportMode", modifier = Modifier.weight(1f)) { importing ->
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                if (importing) {
                    ImportFileBody(form.picked, checking, form.secret, form.secretError) {
                        form.secret = it
                        form.secretError = null
                    }
                } else {
                    WarningCard(VaultCopy.exportWarning(appName), title = VaultCopy.EXPORT_WARNING_TITLE)
                    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        Text(VaultCopy.EXPORT_FILE, style = MaterialTheme.typography.titleMedium)
                        Text(VaultCopy.exportFileBody(items.size, items.sumOf { it.sizeBytes }), style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        VaultCopy.lastExport(config.lastExportMs, config.lastExportItems),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (config.lastExportMs > 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                    SwitchRow(VaultCopy.PASSPHRASE_ROW, VaultCopy.PASSPHRASE_BODY, withPhrase) { form.withPhrase = it }
                    AnimatedVisibility(withPhrase, enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()), exit = fadeOut(motion.effectsFast()) + shrinkVertically(motion.spatial())) {
                        SecretField(
                            value = phrase,
                            label = "Passphrase",
                            error = VaultCopy.PASSPHRASE_WEAK.takeIf { phrase.isNotEmpty() && !phraseOk },
                            onChange = { form.phrase = it },
                        )
                    }
                    // Its own outlined button: reading a file back is the page's second job, not a footnote.
                    OutlinedButton(onClick = ::pickFile, modifier = Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget)) { Text(dotCase(VaultCopy.IMPORT_FILE)) }
                }
            }
        }
        val file = form.picked
        val label = when {
            !reading -> VaultCopy.CHOOSE_WHERE
            file?.info != null -> "Add to Vault"
            else -> "Choose a file"
        }
        VaultButton(
            label = label,
            enabled = when {
                !reading -> items.isNotEmpty() && phraseOk
                file?.info != null -> form.secret.isNotBlank()
                else -> !checking
            },
            onClick = {
                when {
                    !reading -> {
                        pickerHold.take()
                        create.launch(VaultCopy.exportFileName(LocalDate.now()))
                    }
                    file?.info != null -> addFromFile(file)
                    else -> pickFile()
                }
            },
            modifier = Modifier.padding(Spacing.screenMargin),
        )
    }
}

@Composable
private fun ImportFileBody(picked: PickedFile?, checking: Boolean, secret: String, secretError: String?, onSecret: (String) -> Unit) {
    val motion = LocalMotion.current
    Text(
        "Adds the items of an export file to this Vault. Items already here are skipped.",
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    AnimatedContent(
        when {
            checking -> 0
            picked == null -> 1
            picked.info == null -> 2
            else -> 3
        },
        transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effectsFast()) },
        label = "fileState",
    ) { state ->
        when (state) {
            0 -> Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(Spacing.l))
                Text(VaultCopy.CHECKING_FILE, style = MaterialTheme.typography.bodyMedium)
            }
            2 -> Text(
                VaultCopy.DAMAGED_FILE,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            3 -> {
                val info = picked?.info ?: return@AnimatedContent
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.m)) {
                    Surface(
                        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
                        shape = containerShape(GalleryShape.l),
                        modifier = Modifier.fillMaxWidth().dotOutlined(),
                    ) {
                        Text(
                            VaultCopy.fileInfo(info.items, info.bytes, info.createdMs),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(Spacing.cardPadding),
                        )
                    }
                    SecretField(value = secret, label = VaultCopy.secretLabel(info.hasPassphrase), error = secretError, onChange = onSecret)
                }
            }
            else -> Unit
        }
    }
}

/** A hidden-by-default secret entry with a show button; no suggestions, nothing learned by the keyboard. */
@Composable
private fun SecretField(value: String, label: String, error: String?, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = error != null,
        supportingText = error?.let { { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, capitalization = KeyboardCapitalization.None),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = if (visible) "Hide" else "Show")
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun openOrFail(resolver: android.content.ContentResolver, uri: Uri): InputStream =
    resolver.openInputStream(uri) ?: throw IOException("cannot read")
