package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.Spacing

/** INFO (tertiary: scans, partial access), NEUTRAL (surface container), WARNING (error container: data at risk). */
enum class BannerTone { INFO, NEUTRAL, WARNING }

@Immutable
data class BannerAction(val label: String, val onClick: () -> Unit)

/** Container and content colours of a banner [tone]. */
fun BannerTone.colors(scheme: ColorScheme): Pair<Color, Color> = when (this) {
    BannerTone.INFO -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    BannerTone.NEUTRAL -> scheme.surfaceContainer to scheme.onSurface
    BannerTone.WARNING -> scheme.errorContainer to scheme.onErrorContainer
}

/** A banner shows at most two actions (design 6.5); extra ones are dropped. */
fun bannerActions(actions: List<BannerAction>): List<BannerAction> = actions.take(2)

/**
 * A tonal card with an optional icon, one or two lines of text and up to two text buttons (design 6.5). It is a polite
 * live region, so TalkBack reads it when it appears.
 */
@Composable
fun Banner(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: BannerTone = BannerTone.INFO,
    actions: List<BannerAction> = emptyList(),
) {
    val (container, content) = tone.colors(MaterialTheme.colorScheme)
    Surface(
        color = container,
        contentColor = content,
        shape = GalleryShape.l,
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.sm, bottom = if (actions.isEmpty()) Spacing.sm else Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(Spacing.icon))
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = Spacing.s))
            }
            val shown = bannerActions(actions)
            if (shown.isNotEmpty()) {
                Row(Modifier.align(Alignment.End)) {
                    for (a in shown) {
                        TextButton(onClick = a.onClick, colors = ButtonDefaults.textButtonColors(contentColor = content)) { Text(a.label) }
                    }
                }
            }
        }
    }
}
