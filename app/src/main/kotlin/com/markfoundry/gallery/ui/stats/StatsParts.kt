package com.markfoundry.gallery.ui.stats

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.markfoundry.gallery.ui.components.dot.DotCounter
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DotPitch
import com.markfoundry.gallery.ui.components.dot.DotProgress
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/**
 * The container of one section of the Stats screen: a tonal card with 20 dp corners in Standard, an outline with the
 * 28 dp Dot corner (no fill) under Dot, a heading (dot type under Dot) and the content.
 */
@Composable
internal fun StatsCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = containerShape(GalleryShape.l)
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainerLow),
        shape = shape,
        modifier = modifier.fillMaxWidth().dotOutlined(shape),
    ) {
        Column(Modifier.padding(Spacing.cardPadding)) {
            DotHeading(title, Modifier.padding(bottom = Spacing.xs))
            content()
        }
    }
}

/** A tabular figure style so numbers in a column line up. */
internal const val TabularFigures = "tnum"

/** The big number of a card: hero dots (swapping column by column when it changes) under Dot, display text in Standard. */
@Composable
internal fun BigNumber(text: String, spoken: String, modifier: Modifier = Modifier, pitch: DotPitch = DotType.hero) {
    if (LocalUiStyle.current.isDot) {
        DotCounter(text, pitch, modifier, spoken = spoken, ghost = true, fallback = MaterialTheme.typography.displaySmall)
    } else {
        Text(
            text,
            modifier.semantics { contentDescription = spoken },
            style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = TabularFigures),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A small mono label in Dot, plain in Standard: the unit or caption under a number. */
@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        dotCase(text),
        modifier,
        style = MaterialTheme.typography.bodySmall.monoIfDot(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * A row with a name on the left and a figure on the right (Photos, Videos, size). One button when [onClick] is given:
 * a chevron says so, TalkBack hears [spoken], and the row is at least 48 dp tall.
 */
@Composable
internal fun ValueRow(
    label: String,
    value: String,
    spoken: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(GalleryShape.s)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick) else Modifier)
            .heightIn(min = Spacing.touchTarget)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        Column(Modifier.weight(1f).padding(vertical = Spacing.xs)) {
            Caption(label)
            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = TabularFigures).monoIfDot(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (supporting != null) {
                Text(supporting, style = MaterialTheme.typography.bodySmall.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onClick != null) {
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * A name, a figure and a bar under them for [fraction] (0 to 1) of the biggest one. The bar grows in from nothing when
 * it first shows (reduced motion: it is simply there). A button when [onClick] is given; the row is at least 48 dp.
 */
@Composable
internal fun BarRow(
    label: String,
    value: String,
    fraction: Float,
    spoken: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val shown = rememberGrown(fraction)
    Column(
        modifier
            .fillMaxWidth()
            .clip(GalleryShape.s)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = Spacing.touchTarget)
            .padding(vertical = Spacing.xs)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalAlignment = Alignment.Bottom) {
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium.monoIfDot(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TabularFigures).monoIfDot(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Bar({ shown.value }, Modifier.padding(top = Spacing.xs))
    }
}

/**
 * A plain bar: dots in Dot (all one ink, no signal head, at least one lit dot for anything above nothing), a rounded
 * bar on a track in Standard. [progress] is read while drawing, so a growing bar never recomposes.
 */
@Composable
internal fun Bar(progress: () -> Float, modifier: Modifier = Modifier) {
    if (LocalUiStyle.current.isDot) {
        val ink = MaterialTheme.colorScheme.onSurface
        DotProgress({ progress().let { if (it > 0f) it.coerceAtLeast(1f / BAR_DOTS) else it } }, modifier, dots = BAR_DOTS, lit = ink, head = ink)
    } else {
        val fill = MaterialTheme.colorScheme.primary
        val track = MaterialTheme.colorScheme.surfaceContainerHighest
        Canvas(modifier.fillMaxWidth().height(Spacing.s)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = r)
            val w = size.width * progress().coerceIn(0f, 1f)
            if (w > 0f) drawRoundRect(fill, size = Size(maxOf(w, size.height), size.height), cornerRadius = r)
        }
    }
}

/** Dots in a bar: enough to tell 5% apart from 50%, few enough to stay round on a narrow phone. */
private const val BAR_DOTS = 24

/** [target] reached from nothing the first time, then moved with the spatial spring; at once under reduced motion. */
@Composable
internal fun rememberGrown(target: Float): Animatable<Float, AnimationVector1D> {
    val motion = LocalMotion.current
    val shown = remember { Animatable(if (motion.reduced) target else 0f) }
    LaunchedEffect(target, motion.reduced) {
        if (motion.reduced) shown.snapTo(target) else shown.animateTo(target, motion.spatial())
    }
    return shown
}
