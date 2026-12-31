package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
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

/** The longest label of a lone action that sits beside the text ("Allow", "Open Trash"); a longer one would squeeze the text into a narrow column. */
const val BANNER_INLINE_MAX = 10

/**
 * A lone action with a short label sits at the end of the text, so a one-word button does not add a row of its own under it.
 * Two actions, or one with a long label, go in a row under the text.
 */
fun bannerInline(actions: List<BannerAction>): Boolean = bannerActions(actions).singleOrNull()?.let { it.label.length <= BANNER_INLINE_MAX } == true

/** Text over this many lines is read from its first line, so the icon moves up beside it; up to here the icon is centred on the text. */
const val BANNER_CENTRED_LINES = 2

/**
 * A tonal card with an optional icon, a line or two of text and up to two buttons (design 6.5). It is a polite
 * live region, so TalkBack reads it when it appears. Dot (DESIGN-DOT 5): outlined with no fill (a WARNING keeps its
 * container), and a [live] banner (a scan running) leads with a signal dot instead of its icon.
 *
 * The first action of a WARNING is a filled tonal button (it is what to do about the risk); every other action is a text
 * button. A lone short action sits beside the text ([bannerInline]).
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
        val shown = bannerActions(actions)
        val inline = bannerInline(actions)
        val below = shown.isNotEmpty() && !inline
        var lines by remember { mutableIntStateOf(1) }
        val top = lines > BANNER_CENTRED_LINES

        @Composable
        fun Action(index: Int, a: BannerAction) {
            if (index == 0 && tone == BannerTone.WARNING) {
                // The colours of the card, swapped: the strongest pair the tone has, in light and dark.
                FilledTonalButton(
                    onClick = a.onClick, enabled = a.enabled,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = scheme.onErrorContainer, contentColor = scheme.errorContainer),
                ) { Text(dotCase(a.label)) }
            } else {
                TextButton(onClick = a.onClick, enabled = a.enabled, colors = ButtonDefaults.textButtonColors(contentColor = content)) { Text(dotCase(a.label)) }
            }
        }
        Column(Modifier.padding(start = Spacing.m, end = Spacing.s, top = if (inline) Spacing.xs else Spacing.sm, bottom = if (shown.isEmpty()) Spacing.sm else Spacing.xs)) {
            Row(verticalAlignment = if (top) Alignment.Top else Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                // Beside an inline button the row is a button tall: the icon and the first line keep level with each other at the top.
                val lead = if (top && inline) Modifier.padding(top = Spacing.sm) else Modifier
                if (dot && live) {
                    Box(lead) { SignalDot() }
                } else if (icon != null) {
                    Icon(icon, contentDescription = null, modifier = lead.size(Spacing.icon))
                }
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    onTextLayout = { lines = it.lineCount },
                    modifier = Modifier.weight(1f).padding(end = Spacing.s).then(if (inline) Modifier.padding(vertical = Spacing.s) else Modifier),
                )
                if (inline) Action(0, shown.first())
            }
            if (below) {
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    shown.forEachIndexed { i, a -> Action(i, a) }
                }
            }
        }
    }
}
