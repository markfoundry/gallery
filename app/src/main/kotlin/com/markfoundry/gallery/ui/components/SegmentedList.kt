package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.Spacing

/** The four corner radii of one item in a group: top start, top end, bottom end, bottom start. */
data class SegmentCorners(val topStart: Dp, val topEnd: Dp, val bottomEnd: Dp, val bottomStart: Dp)

/** Item [index] of [count]: [outer] corners at the group's two ends, [inner] where items meet (design 6.5). */
fun segmentCorners(index: Int, count: Int, outer: Dp = Corners.l, inner: Dp = Corners.xs): SegmentCorners {
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return SegmentCorners(top, top, bottom, bottom)
}

fun segmentShape(index: Int, count: Int, outer: Dp = Corners.l, inner: Dp = Corners.xs): Shape =
    segmentCorners(index, count, outer, inner).let { RoundedCornerShape(it.topStart, it.topEnd, it.bottomEnd, it.bottomStart) }

/** Builds the rows of a [SegmentedList]. */
class SegmentedListScope internal constructor() {
    internal val rows = mutableListOf<@Composable (Shape) -> Unit>()

    /** A standard row: optional icon well, headline, optional supporting text (two lines at most), optional trailing part. */
    fun item(
        headline: String,
        supporting: String? = null,
        icon: ImageVector? = null,
        onClick: (() -> Unit)? = null,
        enabled: Boolean = true,
        trailing: (@Composable () -> Unit)? = null,
    ) {
        rows += { shape -> SegmentedListItem(headline, shape, supporting = supporting, icon = icon, onClick = onClick, enabled = enabled, trailing = trailing) }
    }

    /** Any content, given the row's shape (clip or draw your own container with it). */
    fun custom(content: @Composable (shape: Shape) -> Unit) {
        rows += content
    }
}

/**
 * A group of rows on `surfaceContainer` with 20 dp outer and 5 dp inner corners and 3 dp between rows (design 6.5),
 * the only list style screens use. Rows are at least `LocalLookTokens.current.listItemMinHeight` (64, or 56 compact).
 * For long lists, put [SegmentedListItem]s with [segmentShape] in a lazy list instead.
 */
@Composable
fun SegmentedList(modifier: Modifier = Modifier, content: SegmentedListScope.() -> Unit) {
    val rows = SegmentedListScope().apply(content).rows
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
        rows.forEachIndexed { i, row -> row(segmentShape(i, rows.size)) }
    }
}

/** One row of a segmented group, usable on its own (in a lazy list) with [segmentShape]. */
@Composable
fun SegmentedListItem(
    headline: String,
    shape: Shape,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val color = MaterialTheme.colorScheme.surfaceContainer
    val body: @Composable () -> Unit = {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = LocalLookTokens.current.listItemMinHeight)
                .padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical)
                .alpha(if (enabled) 1f else DISABLED_ALPHA),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            if (icon != null) IconWell(icon)
            Column(Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (supporting != null) {
                    Text(
                        supporting,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing?.invoke()
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, enabled = enabled, shape = shape, color = color, modifier = modifier.fillMaxWidth(), content = body)
    } else {
        Surface(shape = shape, color = color, modifier = modifier.fillMaxWidth(), content = body)
    }
}

/** Material's disabled content alpha. */
internal const val DISABLED_ALPHA = 0.38f
