package com.markfoundry.gallery.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.dot.DotField
import com.markfoundry.gallery.ui.components.dot.DotFont
import com.markfoundry.gallery.ui.components.dot.DotLoader
import com.markfoundry.gallery.ui.components.dot.DotPictograms
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.HeaderSizes
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** NEUTRAL for "nothing here", ERROR for "this failed", WORKING for "the phone is busy for you" (its well breathes). */
enum class EmptyTone { NEUTRAL, ERROR, WORKING }

internal fun EmptyTone.well(): WellTone = when (this) {
    EmptyTone.NEUTRAL -> WellTone.SECONDARY
    EmptyTone.ERROR -> WellTone.ERROR
    EmptyTone.WORKING -> WellTone.TERTIARY
}

/**
 * The one empty, error and "working" state (design 5.46): a 112 dp icon well, a title, an optional sentence (at most
 * 280 dp wide) and an optional text button, centred in the space it is given. It scrolls when the text is very large.
 * Dot (DESIGN-DOT 5): the icon's pictogram in a [DotField] (or the icon in an outlined circle when there is none), a
 * short title in dot type, an outlined capsule action. [content] sits under the action (a progress bar and buttons, say).
 */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    tone: EmptyTone = EmptyTone.NEUTRAL,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l, vertical = Spacing.xl),
        ) {
            val breathing = tone == EmptyTone.WORKING && !LocalMotion.current.reduced
            val dot = LocalUiStyle.current.isDot
            val pictogram = if (dot) DotPictograms.forIcon(icon.name) else null
            if (dot && tone == EmptyTone.WORKING) {
                // Dot: the phone is busy, so the dot loader stands where the breathing well would (DESIGN-DOT 4).
                DotLoader(size = DotSizes.loader * 2)
            } else if (pictogram != null) {
                DotField(pictogram)
            } else {
                // Design 7.10: reduced motion drops the breathing well.
                IconWell(icon, size = WellSize.LARGE, tone = tone.well(), modifier = if (breathing && !LocalMotion.current.reduced) Modifier.breathing() else Modifier)
            }
            if (dot && title.length <= DotType.MAX_CHARS && DotFont.supports(title)) {
                DotText(title, DotType.header, Modifier.padding(top = Spacing.l), heading = true, fallback = MaterialTheme.typography.titleLarge)
            } else {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Spacing.l).semantics { heading() },
                )
            }
            if (body != null) {
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Spacing.s).widthIn(max = HeaderSizes.emptyBodyMaxWidth),
                )
            }
            if (actionLabel != null && onAction != null) {
                if (dot) {
                    OutlinedButton(onClick = onAction, modifier = Modifier.padding(top = Spacing.m)) { Text(dotCase(actionLabel)) }
                } else {
                    TextButton(onClick = onAction, modifier = Modifier.padding(top = Spacing.sm)) { Text(actionLabel) }
                }
            }
            content()
        }
    }
}

/** Scale 1 to 1.03 and back over 2 s, for the WORKING tone. */
@Composable
private fun Modifier.breathing(): Modifier {
    val scale by rememberInfiniteTransition(label = "breathing").animateFloat(
        initialValue = 1f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(tween(1000), RepeatMode.Reverse),
        label = "well",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
