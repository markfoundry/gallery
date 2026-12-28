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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.markfoundry.gallery.ui.components.dot.DotContainerShape
import com.markfoundry.gallery.ui.components.dot.dotOutline
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.DotCorners
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** The four corner radii of one item in a group: top start, top end, bottom end, bottom start. */
data class SegmentCorners(val topStart: Dp, val topEnd: Dp, val bottomEnd: Dp, val bottomStart: Dp)

/** Item [index] of [count]: [outer] corners at the group's two ends, [inner] where items meet (design 6.5). */
fun segmentCorners(index: Int, count: Int, outer: Dp = Corners.l, inner: Dp = Corners.xs): SegmentCorners {
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return SegmentCorners(top, top, bottom, bottom)
}

fun segmentShape(index: Int, count: Int, outer: Dp = Corners.l, inner: Dp = Corners.xs): Shape = SegmentShape(index, count, outer, inner)

/**
 * The shape of item [index] of [count] in a group: [segmentCorners] as a rounded rectangle, and its place in the
 * group, so the Dot style can draw the group as one outline split by dotted dividers ([forDot], [dotSegmentOutline])
 * without the screens passing anything else.
 */
class SegmentShape internal constructor(val index: Int, val count: Int, private val outer: Dp, private val inner: Dp) : Shape {
    private val rounded = segmentCorners(index, count, outer, inner).let { RoundedCornerShape(it.topStart, it.topEnd, it.bottomEnd, it.bottomStart) }
    val first: Boolean get() = index == 0
    val last: Boolean get() = index == count - 1

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        rounded.createOutline(size, layoutDirection, density)

    override fun equals(other: Any?): Boolean =
        other is SegmentShape && other.index == index && other.count == count && other.outer == outer && other.inner == inner

    override fun hashCode(): Int = ((index * 31 + count) * 31 + outer.hashCode()) * 31 + inner.hashCode()
}

/**
 * The Dot form of a container shape (DESIGN-DOT 3.3): a group item keeps 28 dp only at the group's two ends and is
 * square where rows meet (they are split by a dotted divider instead of a gap); any other container is 28 dp.
 */
fun Shape.forDot(): Shape = when (this) {
    is SegmentShape -> RoundedCornerShape(
        topStart = if (first) DotCorners.large else Corners.none, topEnd = if (first) DotCorners.large else Corners.none,
        bottomEnd = if (last) DotCorners.large else Corners.none, bottomStart = if (last) DotCorners.large else Corners.none,
    )
    else -> DotContainerShape
}

/**
 * Draws a group item's part of the Dot group outline (DESIGN-DOT 4 and 5, "list groups"): 1 dp `outlineVariant` sides,
 * the rounded top on the first row, the rounded bottom on the last, and a dotted divider across the [gap] above every
 * other row, which the sides bridge. Not a [SegmentShape]: the whole outline.
 */
@Composable
fun Modifier.dotSegmentOutline(shape: Shape, gap: Dp = Spacing.groupItemGap): Modifier {
    val line = MaterialTheme.colorScheme.outlineVariant
    val dots = MaterialTheme.colorScheme.outline
    val segment = shape as? SegmentShape ?: return dotOutline(shape.forDot())
    return drawWithCache {
        val stroke = DotSizes.outline.toPx()
        val half = stroke / 2
        val g = gap.toPx()
        val top = if (segment.first) half else -g
        val bottom = segmentBottom(size.height, half, segment.last)
        val r = minOf(DotCorners.large.toPx(), size.height / 2, size.width / 2)
        val path = segmentPath(size.width, top, bottom, half, r, segment.first, segment.last)
        val pitch = DotSizes.dividerPitch.toPx()
        val dotD = DotSizes.dividerDot.toPx()
        val inset = Spacing.m.toPx()
        val n = if (segment.first) 0 else (((size.width - inset * 2) / pitch).toInt() + 1).coerceAtLeast(0)
        val y = -g / 2
        onDrawBehind {
            drawPath(path, line, style = Stroke(stroke))
            for (i in 0 until n) drawCircle(dots, dotD / 2, Offset(inset + i * pitch, y))
        }
    }
}

/**
 * Where the sides of a group item end, counted from its top: the last item ends at its own outline, every other item runs on to the
 * edge of the item below, whose sides start [dotSegmentOutline]'s gap above it. Ending half a stroke short left a hairline notch in the
 * outline at every divider.
 */
internal fun segmentBottom(height: Float, half: Float, last: Boolean): Float = if (last) height - half else height

/** The open outline of one group item: sides from [top] to [bottom], with rounded ends where it starts or ends the group. */
internal fun segmentPath(width: Float, top: Float, bottom: Float, inset: Float, r: Float, first: Boolean, last: Boolean): Path = Path().apply {
    val left = inset
    val right = width - inset
    if (first && last) {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(left, top, right, bottom, CornerRadius(r)))
        return@apply
    }
    if (first) {
        moveTo(left, bottom)
        lineTo(left, top + r)
        arcTo(Rect(left, top, left + 2 * r, top + 2 * r), 180f, 90f, false)
        lineTo(right - r, top)
        arcTo(Rect(right - 2 * r, top, right, top + 2 * r), 270f, 90f, false)
        lineTo(right, bottom)
    } else if (last) {
        moveTo(left, top)
        lineTo(left, bottom - r)
        arcTo(Rect(left, bottom - 2 * r, left + 2 * r, bottom), 180f, -90f, false)
        lineTo(right - r, bottom)
        arcTo(Rect(right - 2 * r, bottom - 2 * r, right, bottom), 90f, -90f, false)
        lineTo(right, top)
    } else {
        moveTo(left, top)
        lineTo(left, bottom)
        moveTo(right, top)
        lineTo(right, bottom)
    }
}

/** Builds the rows of a [SegmentedList]. */
class SegmentedListScope internal constructor() {
    internal val rows = mutableListOf<@Composable (Shape) -> Unit>()

    /**
     * A standard row: optional icon well, headline, optional supporting text (two lines at most), optional trailing part.
     * [destructive]: the row deletes something, so its headline and icon take the error colour.
     */
    fun item(
        headline: String,
        supporting: String? = null,
        icon: ImageVector? = null,
        onClick: (() -> Unit)? = null,
        enabled: Boolean = true,
        trailing: (@Composable () -> Unit)? = null,
        destructive: Boolean = false,
    ) {
        rows += { shape ->
            SegmentedListItem(headline, shape, supporting = supporting, icon = icon, onClick = onClick, enabled = enabled, trailing = trailing, destructive = destructive)
        }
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
    destructive: Boolean = false,
) {
    val dot = LocalUiStyle.current.isDot
    val color = if (dot) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer
    val outlined = if (dot) Modifier.dotSegmentOutline(shape) else Modifier
    val clip = if (dot) shape.forDot() else shape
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
            if (icon != null) IconWell(icon, tone = if (destructive) WellTone.ERROR else WellTone.SECONDARY)
            Column(Modifier.weight(1f)) {
                Text(
                    headline,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
        Surface(onClick = onClick, enabled = enabled, shape = clip, color = color, modifier = modifier.fillMaxWidth().then(outlined), content = body)
    } else {
        Surface(shape = clip, color = color, modifier = modifier.fillMaxWidth().then(outlined), content = body)
    }
}

/** Material's disabled content alpha. */
internal const val DISABLED_ALPHA = 0.38f
