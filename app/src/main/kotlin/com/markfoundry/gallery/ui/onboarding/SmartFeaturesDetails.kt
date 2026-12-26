package com.markfoundry.gallery.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.ml.ModelCatalog
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.models.ModelsText
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * "Details" on the smart features step: for each model the download holds, its name, its size, each file's name, exact size and
 * the start of its SHA-256, and the host it comes from; then what is sent and what is checked, in the words of the per-model
 * sheet. Read only: there is nothing to answer here, so nothing is allowed or queued by opening or closing it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartFeaturesDetails(onClose: () -> Unit, models: List<CatalogModel> = ModelCatalog.all) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = sheet, shape = GalleryShape.sheet, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            DotHeading(SmartSetupCopy.DETAILS_TITLE, style = MaterialTheme.typography.titleLarge, maxLines = Int.MAX_VALUE)
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.m),
            ) {
                for (model in SmartDetails.ordered(models)) ModelDetails(model, locale)
                Text(ModelsText.SENT, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(ModelsText.CHECKED, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button(
                onClick = { scope.launch { sheet.hide() }.invokeOnCompletion { onClose() } },
                modifier = Modifier.fillMaxWidth().padding(top = Spacing.m).heightIn(min = Spacing.touchTarget),
            ) { Text(dotCase(SmartSetupCopy.DETAILS_CLOSE)) }
        }
    }
}

@Composable
private fun ModelDetails(model: CatalogModel, locale: Locale) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(model.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Text(ModelsText.totalLine(model, locale), style = MaterialTheme.typography.bodyMedium)
        for (line in SmartDetails.lines(model, locale)) Text(line, style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

/** What the details list for a model, as plain lines (unit tested): the same facts the model's own sheet shows. */
object SmartDetails {
    /** The models in the order they download: smallest first. */
    fun ordered(models: List<CatalogModel>): List<CatalogModel> = com.markfoundry.gallery.ml.SmartSetup.queueOrder(models)

    /** One line for each file (name, exact size, the start of its SHA-256), then the source host. */
    fun lines(model: CatalogModel, locale: Locale): List<String> = ModelsText.fileLines(model, locale) + ModelsText.sourceLine(model)
}
