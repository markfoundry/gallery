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
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.SignalDot
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.theme.Spacing

/** INFO (tertiary: scans, partial access), NEUTRAL (surface container), WARNING (error container: data at risk). */
enum class BannerTone { INFO, NEUTRAL, WARNING }

@Immutable
data class BannerAction(val label: String, val onClick: () -> Unit) {
    /** False for [disabled]: the button is shown dimmed and does nothing. */
    val enabled: Boolean get() = onClick !== Unavailable

    companion object {
        private val Unavailable: () -> Unit = {}

        /** An action that is there but cannot be used now (it waits for something): drawn as a disabled button. */
        fun disabled(label: String): BannerAction = BannerAction(label, Unavailable)
    }
}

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
 * live region, so TalkBack reads it when it appears. Dot (DESIGN-DOT 5): outlined with no fill (a WARNING keeps its
 * container), and a [live] banner (a scan running) leads with a signal dot instead of its icon.
 */
@Composable
fun Banner(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: BannerTone = BannerTone.INFO,
    actions: List<BannerAction> = emptyList(),
    live: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val dot = LocalUiStyle.current.isDot
    val outlined = dot && tone != BannerTone.WARNING
    val (container, content) = if (outlined) Color.Transparent to scheme.onSurface else tone.colors(scheme)
    Surface(
        color = container,
        contentColor = content,
        shape = if (dot) DotContainerShape else GalleryShape.l,
        modifier = modifier.fillMaxWidth().then(if (outlined) Modifier.dotOutline() else Modifier).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = Spacing.sm, bottom = if (actions.isEmpty()) Spacing.sm else Spacing.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (dot && live) {
                    SignalDot()
                } else if (icon != null) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(Spacing.icon))
                }
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = Spacing.s))
            }
            val shown = bannerActions(actions)
            if (shown.isNotEmpty()) {
                Row(Modifier.align(Alignment.End)) {
                    for (a in shown) {
                        TextButton(onClick = a.onClick, enabled = a.enabled, colors = ButtonDefaults.textButtonColors(contentColor = content)) { Text(dotCase(a.label)) }
                    }
                }
            }
        }
    }
}
