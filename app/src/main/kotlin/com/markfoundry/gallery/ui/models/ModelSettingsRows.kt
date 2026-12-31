package com.markfoundry.gallery.ui.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ml.ModelDownloadGuard
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ml.smart.ModelPhase
import com.markfoundry.gallery.ml.smart.SmartRuntime
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.settings.DetailsLink
import com.markfoundry.gallery.ui.settings.DetailsSheet
import com.markfoundry.gallery.ui.settings.RollingText
import com.markfoundry.gallery.ui.settings.RowContent
import com.markfoundry.gallery.ui.settings.RowSurface
import com.markfoundry.gallery.ui.settings.SettingSwitch
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.tabular

/**
 * Settings > Privacy > "Allow model downloads": the master switch. Off (the default), Photos asks on a sheet before each
 * model. On, it downloads what its features need without asking. Turning it on is confirmed with the sources and what is
 * sent; turning it off withdraws every permission given on earlier sheets (the line under the switch says so).
 */
@Composable
fun AllowDownloadsRow(shape: Shape, flash: Boolean, icon: ImageVector?) {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    val downloads = rememberModelDownloads()
    val consent by runtime.consent.flow.collectAsStateWithLifecycle()
    var confirm by rememberSaveable { mutableStateOf(false) }
    val allowed = ModelCatalog.all.count { it.consentKey in consent.models }
    var details by rememberSaveable { mutableStateOf(false) }
    SwitchRow(
        title = "Allow model downloads",
        supporting = ModelsText.allowBrief(consent.allowAll, allowed),
        checked = consent.allowAll,
        icon = icon,
        shape = shape,
        flash = flash,
        // On: the whole sentence (the sources, and what turning it off withdraws) is one tap away.
        onDetails = if (consent.allowAll) ({ details = true }) else null,
    ) { on -> if (on) confirm = true else downloads.setAllowAll(false) }
    if (details) {
        DetailsSheet("Allow model downloads", onDismiss = { details = false }) {
            Text(ModelsText.allowLine(consent.allowAll, allowed), style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(ModelsText.ALLOW_TITLE) },
            text = { Text(ModelsText.allowBody()) },
            confirmButton = {
                Button(onClick = {
                    confirm = false
                    downloads.setAllowAll(true)
                }) { Text(ModelsText.ALLOW_CONFIRM) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(ModelsText.CANCEL) } },
        )
    }
}

/** "Download on mobile data": off, downloads wait for an unmetered network (Wi-Fi). */
@Composable
fun DownloadOnMobileRow(shape: Shape, flash: Boolean, icon: ImageVector?) {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    val downloads = rememberModelDownloads()
    val consent by runtime.consent.flow.collectAsStateWithLifecycle()
    SwitchRow(
        title = "Download on mobile data",
        supporting = ModelsText.mobileLine(consent.mobileData),
        checked = consent.mobileData,
        icon = icon,
        shape = shape,
        flash = flash,
    ) { on -> downloads.setMobileData(on) }
}

@Composable
private fun SwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    icon: ImageVector?,
    shape: Shape,
    flash: Boolean,
    onDetails: (() -> Unit)? = null,
    onToggle: (Boolean) -> Unit,
) {
    val haptics = LocalHaptics.current
    RowSurface(
        shape,
        highlight = flash,
        onClick = {
            haptics.perform(if (checked) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
            onToggle(!checked)
        },
        role = Role.Switch,
        semantics = { toggleableState = ToggleableState(checked) },
    ) {
        RowContent(title, supporting, icon = icon, below = onDetails?.let { open -> { DetailsLink(onClick = open) } }) { SettingSwitch(checked, true, onChange = null) }
    }
}

/** What one model row shows: its state, size and the buttons that fit; a model nobody has asked for yet is not listed. */
private class ModelRow(val model: CatalogModel, val ui: ModelUi, val sizes: ModelSizes)

/**
 * "Downloaded models": each model that is here, being fetched or damaged, with its size and Delete (after a confirm),
 * then "Delete all models". Smart search's model and the cut-out model are always listed, so their Download is one tap from
 * Settings (Cutout has no settings page of its own; Live Text has, and is listed once it is asked for). Nothing is deleted
 * without a tap on the confirm.
 */
@Composable
fun DownloadedModelsRows(flash: Boolean) {
    val context = LocalContext.current
    val runtime = remember(context) { ModelRuntime.get(context) }
    val downloads = rememberModelDownloads()
    val consent by runtime.consent.flow.collectAsStateWithLifecycle()
    val locale = LocalConfiguration.current.locales[0]
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    val all = ModelCatalog.all
    val copying by remember(context) { SmartRuntime.get(context).models }.collectAsStateWithLifecycle()
    val sideloading = copying.phase == ModelPhase.INSTALLING
    val rows = all.map { m ->
        val ui = rememberModelUi(m).value
        ModelRow(m, ui, rememberModelSizes(m, ui).value)
    }.filter { it.model === ModelCatalog.CLIP || it.model === ModelCatalog.CUTOUT || it.ui !is ModelUi.Missing || it.sizes.total > 0 }
    val here = rows.sumOf { it.sizes.total }
    // While the setup's queue runs: one line on top with the sum of the three ("Getting smart features 43%, 75 MB of about 175 MB").
    val group by rememberSmartRow { models -> models.forEach(downloads::request) }.current
    val queue = group?.takeIf { it.kind == SmartRowKind.DOWNLOADING || it.kind == SmartRowKind.PAUSED || it.kind == SmartRowKind.WAITING }
    val head = if (queue != null) 1 else 0
    val count = head + rows.size + if (here > 0) 1 else 0
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        if (queue != null) {
            RowSurface(segmentShape(0, count), highlight = flash) {
                // The percent is the row's value: at the end, where every other row has its value, and it rolls as it grows.
                RowContent(SmartRowText.label(queue), SmartRowText.groupLine(queue, locale), icon = Icons.Outlined.CloudDownload) {
                    SmartRowText.percent(queue)?.let { RollingText(it, MaterialTheme.typography.labelLarge.tabular, MaterialTheme.colorScheme.primary) }
                }
                if (queue.kind != SmartRowKind.WAITING) {
                    LinearProgressIndicator(
                        progress = { queue.percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.listItemHorizontal).padding(bottom = Spacing.sm),
                    )
                }
            }
        }
        rows.forEachIndexed { i, row ->
            val m = row.model
            RowSurface(segmentShape(i + head, count), highlight = flash && i == 0 && head == 0) {
                // Files being copied in from a folder (Smart search): no Download until that is done.
                val held = !ModelDownloadGuard.mayStart(m, sideloading)
                RowContent(m.title, if (held) ModelsText.COPYING_FILES else ModelsText.stateLine(row.ui, m, row.sizes.onDisk, locale, row.sizes.partial), icon = Icons.Outlined.Memory)
                ModelProgress(row.ui, m)
                if (!held) ModelActions(m, row.ui, downloads, row.sizes.partial, onDelete = if (row.sizes.total > 0) ({ deleting = m.id }) else null) {
                    if (m.consentKey in consent.models && !consent.allowAll) TextButton(onClick = { downloads.askFirstAgain(m) }) { Text(dotCase(ModelsText.ASK_AGAIN)) }
                }
            }
        }
        if (here > 0) {
            RowSurface(segmentShape(head + rows.size, count), onClick = { deleting = ALL }, role = Role.Button) {
                val n = rows.count { it.sizes.total > 0 }
                RowContent(ModelsText.DELETE_ALL, "$n ${if (n == 1) "model" else "models"}, ${SizeFormat.bytes(here, locale)}", icon = Icons.Outlined.DeleteOutline, destructive = true)
            }
        }
    }
    val target = deleting
    if (target != null) {
        val model = all.firstOrNull { it.id == target }
        val title = if (model != null) ModelsText.deleteTitle(model) else ModelsText.DELETE_ALL_TITLE
        val body = if (model != null) {
            ModelsText.deleteBody(model, rows.firstOrNull { it.model === model }?.sizes?.total ?: 0, locale, consent.allowAll)
        } else {
            ModelsText.deleteAllBody(here, locale, consent.allowAll)
        }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                Button(
                    onClick = {
                        deleting = null
                        if (model != null) downloads.delete(model) else downloads.deleteAll()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                ) { Text(ModelsText.DELETE) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(ModelsText.CANCEL) } },
        )
    }
}

private const val ALL = "all"
