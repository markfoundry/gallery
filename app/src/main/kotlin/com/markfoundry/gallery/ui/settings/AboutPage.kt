package com.markfoundry.gallery.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Copyright
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.R
import com.markfoundry.gallery.icon.Launcher
import com.markfoundry.gallery.ml.ModelRuntime
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.OpenSourceLicences
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.ui.components.AppMark
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WellSizes
import com.markfoundry.gallery.ui.tour.TourCopy
import com.markfoundry.gallery.ui.tour.tourStopsNow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Version, the licence, what stays on this phone, the network promise and, once [PrivacyLinks.POLICY_URL] is set, the privacy
 * policy. That row is the only link: it leaves the app for the browser (ACTION_VIEW), the app opens no connection for it.
 */
@Composable
fun AboutCard(facts: PackageFacts, shape: Shape, flash: Boolean, launcher: Launcher) {
    val name = stringResource(R.string.app_name)
    val context = LocalContext.current
    RowSurface(shape, highlight = flash) {
        Column(Modifier.padding(Spacing.cardPadding)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
                AppMark(WellSizes.mediumBox, launcher)
                Column {
                    Text(name, style = MaterialTheme.typography.headlineSmall)
                    Text("Version ${facts.versionName} (${facts.versionCode})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!AppInfo.NAME_IS_FINAL) AboutLine(Icons.AutoMirrored.Outlined.Label, AboutText.WORKING_NAME_TITLE, AboutText.WORKING_NAME)
            AboutLine(Icons.Outlined.Gavel, AboutText.LICENCE_TITLE, AboutText.LICENCE)
            AboutLine(Icons.Outlined.Copyright, "Copyright", AboutText.COPYRIGHT)
            AboutLine(Icons.Outlined.PhoneAndroid, AboutText.ON_PHONE_TITLE, AboutText.ON_PHONE)
            AboutLine(Icons.Outlined.CloudDownload, "Network", AboutText.network(PrivacyLinks.shown))
            if (PrivacyLinks.shown) {
                AboutLink(Icons.Outlined.PrivacyTip, AboutText.POLICY_TITLE, AboutText.POLICY) { PrivacyLinks.open(context) }
            }
        }
    }
}

/** One line of the card that opens something outside the app: 48 dp tall at least, announced as a button that opens the browser. */
@Composable
private fun AboutLink(icon: ImageVector, title: String, text: String, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = Spacing.m).heightIn(min = Spacing.touchTarget)
            .clickable(role = Role.Button, onClickLabel = AboutText.POLICY_OPENS, onClick = onOpen),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AboutLine(icon: ImageVector, title: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(top = Spacing.m), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** About's replay of the app tour: how many tips there are for this phone right now (it follows the models), then the tour. */
@Composable
fun TakeTourRow(settings: AppSettings, shape: Shape, flash: Boolean, onStart: () -> Unit) {
    val context = LocalContext.current
    val consent by remember(context) { ModelRuntime.get(context).consent.flow }.collectAsStateWithLifecycle()
    // How many tips there are for this phone right now (it follows the models); a general line until that is read.
    val count by produceState<Int?>(null, settings.smartSearchEnabled, consent) { value = tourStopsNow(context, settings).size }
    NavRow(
        TourCopy.ABOUT_TITLE,
        count?.let(TourCopy::aboutSubtitle) ?: TourCopy.ABOUT_SUBTITLE_UNKNOWN,
        shape,
        onClick = onStart,
        icon = Icons.Outlined.Lightbulb,
        highlight = flash,
    )
}

/** About's link to the licences page (design 5.38 group 3): how many libraries and licences, then the page. */
@Composable
fun LicencesLink(shape: Shape, flash: Boolean, onOpen: () -> Unit) {
    val groups = remember { OpenSourceLicences.byLicence() }
    NavRow(
        // The page's own title, so the row and the page it opens cannot be called two things.
        Page.LICENCES.title,
        "${OpenSourceLicences.all.size} libraries under ${groups.size} licences, and ${OpenSourceLicences.models.size} models",
        shape,
        onClick = onOpen,
        icon = Icons.Outlined.Gavel,
        highlight = flash,
    )
}

/**
 * Settings > About > Licences: each licence with the libraries under it (name and maker), and its full
 * text one tap away. Texts are read from `res/raw` off the main thread; nothing here opens a link.
 */
@Composable
fun LicenceTexts(flash: Boolean) {
    val groups = remember { OpenSourceLicences.byLicence() }
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupGap)) {
        Text(
            "${AppInfo.NAME} is built with these libraries. Each one is used under the licence shown with it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = Spacing.xs),
        )
        groups.forEachIndexed { gi, (licence, libraries) ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
                GroupLabel(licence.title)
                val rows = libraries.size + 1
                libraries.forEachIndexed { i, lib ->
                    RowSurface(segmentShape(i, rows), highlight = flash && gi == 0 && i == 0) { RowContent(lib.name, lib.by) }
                }
                LicenceText(licence, segmentShape(rows - 1, rows))
            }
        }
        // Smart search's model: not in the app (downloaded after the user agrees, or added from a folder), listed with its own licence.
        // One Models header above the first group; the groups under it differ by licence, which each row names.
        OpenSourceLicences.models.groupBy { it.licence }.entries.forEachIndexed { gi, (licence, models) ->
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
                if (gi == 0) GroupLabel("Models")
                val rows = models.size + 1
                models.forEachIndexed { i, m -> RowSurface(segmentShape(i, rows)) { RowContent(m.name, "${m.by}. ${licence.title}") } }
                LicenceText(licence, segmentShape(rows - 1, rows))
            }
        }
    }
}

/** "Show licence text": expands to the licence in full (selectable), read once from `res/raw` and reflowed to fit. */
@Composable
private fun LicenceText(licence: OpenSourceLicences.Licence, shape: Shape) {
    val context = LocalContext.current
    val motion = LocalMotion.current
    var open by rememberSaveable(licence) { mutableStateOf(false) }
    val text by produceState<String?>(null, licence, open) {
        if (open && value == null) {
            value = withContext(Dispatchers.IO) {
                OpenSourceLicences.reflow(context.resources.openRawResource(licence.raw()).bufferedReader().use { it.readText() })
            }
        }
    }
    RowSurface(shape, onClick = { open = !open }, role = Role.Button, onClickLabel = if (open) "Hide licence text" else "Show licence text") {
        RowContent(if (open) "Hide licence text" else "Show licence text", null, icon = Icons.Outlined.Description) {
            val turn by animateFloatAsState(if (open) HALF_TURN else 0f, motion.spatialFast(), label = "chevron")
            Icon(
                Icons.Outlined.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.graphicsLayer { rotationZ = turn },
            )
        }
        AnimatedVisibility(
            visible = open && text != null,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effectsFast()),
        ) {
            SelectionContainer {
                Text(
                    text.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = Spacing.listItemHorizontal, end = Spacing.listItemHorizontal, bottom = Spacing.m),
                )
            }
        }
    }
}

private const val HALF_TURN = 180f

/** The text file of a licence (R8 keeps raw files only when they are referenced like this). */
private fun OpenSourceLicences.Licence.raw(): Int = when (this) {
    OpenSourceLicences.Licence.APACHE_2 -> R.raw.licence_apache_2_0
    OpenSourceLicences.Licence.MIT -> R.raw.licence_mit_onnxruntime
    OpenSourceLicences.Licence.BSD_3 -> R.raw.licence_bsd_3_protobuf
    OpenSourceLicences.Licence.BOUNCY_CASTLE -> R.raw.licence_bouncy_castle
    OpenSourceLicences.Licence.MIT_CLIP -> R.raw.licence_mit_clip
    OpenSourceLicences.Licence.MIT_YUNET -> R.raw.licence_mit_yunet
    OpenSourceLicences.Licence.APACHE_2_PADDLEOCR -> R.raw.licence_apache_2_paddleocr
    OpenSourceLicences.Licence.APACHE_2_RAPIDOCR -> R.raw.licence_apache_2_rapidocr
    OpenSourceLicences.Licence.MPL_2 -> R.raw.licence_mpl_2_uniffi
    OpenSourceLicences.Licence.MIT_BYTES -> R.raw.licence_mit_bytes
    OpenSourceLicences.Licence.BSD_3_SUBTLE -> R.raw.licence_bsd_3_subtle
}
