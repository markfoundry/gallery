package com.markfoundry.gallery.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelUi
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing

/** The bar of a running download. It grows in when the download starts and folds away when it ends. Spoken every 10 percent. */
@Composable
fun ModelProgress(ui: ModelUi, model: CatalogModel, modifier: Modifier = Modifier) {
    val motion = LocalMotion.current
    val target = when (ui) {
        is ModelUi.Downloading -> ModelsText.percent(ui.done, ui.total) / 100f
        ModelUi.Ready -> 1f
        else -> 0f
    }
    val fraction = animateFloatAsState(target, motion.effects(), label = "modelDownload")
    AnimatedVisibility(
        ui is ModelUi.Downloading,
        enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
        exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
    ) {
        LinearProgressIndicator(
            progress = { fraction.value },
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.listItemHorizontal)
                .semantics {
                    contentDescription = (ui as? ModelUi.Downloading)?.let { "${model.title}. ${ModelsText.spoken(it)}" } ?: "Downloading ${model.title}"
                    liveRegion = LiveRegionMode.Polite
                },
        )
    }
}

/**
 * The buttons that fit where [model] stands: Download (Resume when part of it is here), Download now on mobile data while it
 * waits for Wi-Fi, Cancel while it is queued, running or retrying, Try again after a failure that a second attempt can fix,
 * Delete when it is here ([onDelete] is null where the screen keeps its own Remove). [idleExtras] sit after Download: the
 * Smart search page puts Choose folder and Choose files there. [retryAnyFailure]: a screen that has no row of its own to fall back
 * on (Cut out) offers Try again after every failure, also the ones a second attempt may not fix (a 404, a refused address): a new
 * request replaces the failed work, so an app update that fixes the address is not held back by the old failure.
 */
@Composable
fun ModelActions(
    model: CatalogModel,
    ui: ModelUi,
    downloads: ModelDownloads,
    partialBytes: Long,
    modifier: Modifier = Modifier,
    onDelete: (() -> Unit)? = null,
    retryAnyFailure: Boolean = false,
    idleExtras: @Composable () -> Unit = {},
) {
    FlowRow(
        modifier.padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, top = Spacing.s, bottom = Spacing.sm),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val download = ModelsText.downloadLabel(model, partialBytes)
        when (ui) {
            ModelUi.Ready -> if (onDelete != null) TextButton(onClick = onDelete) { Text(dotCase(ModelsText.DELETE)) }
            is ModelUi.Missing -> {
                FilledTonalButton(onClick = { downloads.request(model) }) { Text(dotCase(download)) }
                idleExtras()
            }
            is ModelUi.Corrupt -> {
                FilledTonalButton(onClick = { downloads.request(model) }) { Text(dotCase(download)) }
                idleExtras()
                if (onDelete != null) TextButton(onClick = onDelete) { Text(dotCase(ModelsText.DELETE)) }
            }
            is ModelUi.Waiting -> {
                if (!ui.onMobile) FilledTonalButton(onClick = { downloads.request(model, mobileOnce = true) }) { Text(dotCase(ModelsText.DOWNLOAD_NOW_ON_MOBILE)) }
                OutlinedButton(onClick = { downloads.cancel(model) }) { Text(dotCase(ModelsText.CANCEL)) }
            }
            is ModelUi.Downloading, is ModelUi.Retrying ->
                OutlinedButton(onClick = { downloads.cancel(model) }) { Text(dotCase(ModelsText.CANCEL)) }
            is ModelUi.Failed -> {
                when (ModelsText.failureButton(ui.failure, retryAnyFailure)) {
                    FailureButton.DOWNLOAD -> FilledTonalButton(onClick = { downloads.request(model) }) { Text(dotCase(download)) }
                    FailureButton.TRY_AGAIN -> FilledTonalButton(onClick = { downloads.request(model) }) { Text(dotCase(ModelsText.RETRY)) }
                    FailureButton.NONE -> Unit
                }
                idleExtras()
            }
        }
    }
}

/** Whether the model's files are being fetched or waited for, so a screen can hold back the actions that would race them. */
fun ModelUi.isBusy(): Boolean = this is ModelUi.Downloading || this is ModelUi.Waiting || this is ModelUi.Retrying
