package com.markfoundry.gallery.ui.models

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ml.CatalogModel
import com.markfoundry.gallery.settings.PrivacyReport
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DotSheetHandle
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.onboarding.SheetMotion
import com.markfoundry.gallery.ui.onboarding.entering
import com.markfoundry.gallery.ui.onboarding.rememberEntrance
import com.markfoundry.gallery.ui.onboarding.topEdge
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * The first time a feature needs a model file: what is fetched (each file, its exact size and the start of its SHA-256),
 * from which host, what is sent, what is checked, and "Download" or "Not now". Download allows this model only. Swiping the
 * sheet down, the scrim and Back count as "Not now". Same look and motion as the media-management sheet: Material's sheet
 * (the kit's under Dot), content rising in after it, still when motion is reduced.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelConsentSheet(model: CatalogModel, mobileData: Boolean, onDownload: () -> Unit, onNotNow: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val motion = LocalMotion.current
    val locale = LocalConfiguration.current.locales[0]
    val title = remember { FocusRequester() }
    val content = rememberEntrance(SheetMotion.ITEMS, SheetMotion.BASE_MS, SheetMotion.STEP_MS, motion.effects(), play = !motion.reduced)
    val rise = with(LocalDensity.current) { Spacing.s.toPx() }
    fun Modifier.part(i: Int) = entering({ content[i].value }, rise)
    fun closeThen(answer: () -> Unit) {
        scope.launch { sheet.hide() }.invokeOnCompletion { answer() }
    }
    ModalBottomSheet(
        onDismissRequest = onNotNow,
        sheetState = sheet,
        shape = GalleryShape.sheet,
        containerColor = scheme.surfaceContainerLow,
        dragHandle = if (LocalUiStyle.current.isDot) {
            { DotSheetHandle() }
        } else {
            {
                val edge = if (LocalThemeFlags.current.amoled) Modifier.topEdge(scheme.outlineVariant) else Modifier
                Box(edge.fillMaxWidth(), contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l)) {
            IconWell(Icons.Outlined.CloudDownload, Modifier.part(0))
            DotHeading(
                ModelsText.sheetTitle(model),
                Modifier.padding(top = Spacing.m).part(1).focusRequester(title).focusable(),
                style = MaterialTheme.typography.titleLarge,
                maxLines = Int.MAX_VALUE,
            )
            // The facts scroll (five file lines on a small phone at a large font); the two buttons stay in reach.
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).part(2),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                Facts(model, mobileData, locale)
            }
            Column(Modifier.part(3)) {
                Button(
                    onClick = { closeThen(onDownload) },
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.l).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(ModelsText.DOWNLOAD)) }
                TextButton(
                    onClick = { closeThen(onNotNow) },
                    modifier = Modifier.fillMaxWidth().padding(top = Spacing.s).heightIn(min = Spacing.touchTarget),
                ) { Text(dotCase(ModelsText.NOT_NOW)) }
            }
        }
        LaunchedEffect(Unit) { title.requestFocus() }
    }
}

@Composable
private fun Facts(model: CatalogModel, mobileData: Boolean, locale: Locale) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val motion = LocalMotion.current
    // What it is for, how big, from where, what is sent and on which network: the five things to decide on. The whole statement,
    // each file with its fingerprint and the request details are the same words as before, one tap down.
    Text(model.purpose, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = Spacing.sm))
    Text(ModelsText.totalLine(model, locale), style = MaterialTheme.typography.titleSmall)
    for (line in listOf(ModelsText.sourceLine(model), ModelsText.SENT_BRIEF, ModelsText.networkLine(mobileData))) {
        Text(line, style = MaterialTheme.typography.bodyMedium, color = muted)
    }
    var technical by rememberSaveable { mutableStateOf(false) }
    TextButton(
        onClick = { technical = !technical },
        contentPadding = PaddingValues(horizontal = 0.dp),
        modifier = Modifier.semantics { stateDescription = if (technical) "Expanded" else "Collapsed" },
    ) {
        Text(dotCase(ModelsText.TECHNICAL))
        Icon(if (technical) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
    }
    AnimatedVisibility(
        technical,
        enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
        exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effectsFast()),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(PrivacyReport.HONEST_SENTENCE, style = MaterialTheme.typography.bodyMedium, color = muted)
            Column {
                for (line in ModelsText.fileLines(model, locale)) Text(line, style = MaterialTheme.typography.bodySmall, color = muted)
            }
            for (line in listOf(ModelsText.SENT, ModelsText.CHECKED, ModelsText.licenceLine(model))) {
                Text(line, style = MaterialTheme.typography.bodyMedium, color = muted)
            }
        }
    }
}
