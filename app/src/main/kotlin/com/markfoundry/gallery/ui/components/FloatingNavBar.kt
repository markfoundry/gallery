package com.markfoundry.gallery.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.NavLabels
import com.markfoundry.gallery.ui.theme.BarSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.tour.tourTarget
import com.markfoundry.gallery.ui.tour.tourTargetForTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** A top-level destination: Outlined [icon] normally, Filled [selectedIcon] when selected (design 2.8). */
@Immutable
data class NavItem(val key: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector)

/** Whether an item shows its label under [labels]. */
fun showsLabel(labels: NavLabels, selected: Boolean): Boolean = when (labels) {
    NavLabels.ALWAYS -> true
    NavLabels.SELECTED -> selected
    NavLabels.NEVER -> false
}

/** The pill drops its labels when it would come closer than this to the screen edges (design 8). */
private val EDGE_ROOM = Spacing.xl

/**
 * The floating navigation pill (design 6.2): 64 dp high, `surfaceContainerHigh` at 94%, the level-3 shadow (a 1 dp
 * `outlineVariant` border in pure black). The selected item is a `secondaryContainer` pill with its filled icon and,
 * per [labels], its name; the width change runs on the fast spatial spring. When the pill would be wider than the
 * screen minus 32 dp (very large text) it shows icons only. Items are tabs in a selectable group, and the bar is
 * last in TalkBack order although it draws on top.
 *
 * Dot (DESIGN-DOT 5, 7.D5): a black surface with the outline, Outlined icons only, mono uppercase labels, and the
 * inverted capsule drawn once behind the row so it hops to the new tab in 3 steps while the label types in.
 */
@Composable
fun FloatingNavBar(
    items: List<NavItem>,
    selectedKey: String?,
    labels: NavLabels,
    onSelect: (NavItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    SubcomposeLayout(modifier.semantics { isTraversalGroup = true; traversalIndex = 1f }) { constraints ->
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth - EDGE_ROOM.roundToPx() else Int.MAX_VALUE
        var bar = subcompose(labels) { PillRow(items, selectedKey, labels, onSelect) }.first().measure(Constraints())
        if (labels != NavLabels.NEVER && bar.width > room) {
            bar = subcompose(NavLabels.NEVER) { PillRow(items, selectedKey, NavLabels.NEVER, onSelect) }.first().measure(Constraints())
        }
        layout(bar.width, bar.height) { bar.place(0, 0) }
    }
}

@Composable
private fun PillRow(items: List<NavItem>, selectedKey: String?, labels: NavLabels, onSelect: (NavItem) -> Unit) {
    val flags = LocalThemeFlags.current
    val scheme = MaterialTheme.colorScheme
    val shape = GalleryShape.full
    val shadow = if (flags.dark) Color.Black.copy(alpha = 0.6f) else Color.Black
    val hop = if (flags.dot) rememberCapsuleHop() else null
    val haptics = LocalHaptics.current
    Row(
        Modifier
            .then(if (flags.amoled) Modifier else Modifier.shadow(FLOATING_SHADOW, shape, ambientColor = shadow, spotColor = shadow))
            .clip(shape)
            .background(if (flags.dot) scheme.surface else scheme.surfaceContainerHigh.copy(alpha = 0.94f))
            .then(if (flags.amoled) Modifier.border(1.dp, scheme.outlineVariant, shape) else Modifier)
            .height(Spacing.barHeight)
            .padding(Spacing.s)
            .then(if (hop != null) hop.draw(scheme.secondaryContainer) else Modifier)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (item in items) {
            val selected = item.key == selectedKey
            val select = if (hop != null) {
                {
                    if (!selected) haptics.perform(HapticFeedbackType.SegmentTick)
                    onSelect(item)
                }
            } else {
                { onSelect(item) }
            }
            NavPill(item, selected, showsLabel(labels, selected), hop, select)
        }
    }
}

/**
 * The Dot selection capsule (7.D5): the selected pill reports its bounds, the capsule's start and width step there
 * with `ratchet(3, 120)` (instant under reduced motion), read only in the draw phase. The first bounds snap.
 */
@Stable
private class CapsuleHop(private val scope: CoroutineScope, private val motion: MotionTokens) {
    val x = Animatable(0f)
    val width = Animatable(0f)

    fun moveTo(left: Float, w: Float) {
        if (left == x.targetValue && w == width.targetValue) return
        val first = width.targetValue == 0f
        scope.launch { if (first) x.snapTo(left) else x.animateTo(left, motion.ratchet(HOP_STEPS, HOP_MS)) }
        scope.launch { if (first) width.snapTo(w) else width.animateTo(w, motion.ratchet(HOP_STEPS, HOP_MS)) }
    }

    fun draw(color: Color): Modifier = Modifier.drawBehind {
        val w = width.value
        if (w > 0f) drawRoundRect(color, Offset(x.value, 0f), Size(w, size.height), CornerRadius(size.height / 2))
    }
}

@Composable
private fun rememberCapsuleHop(): CapsuleHop {
    val scope = rememberCoroutineScope()
    val motion = LocalMotion.current
    return remember(scope, motion) { CapsuleHop(scope, motion) }
}

private const val HOP_STEPS = 3
private const val HOP_MS = 120

/** The Dot label types in one character per 20 ms, at most 7 steps (7.D5). */
private const val TYPE_MS_PER_CHAR = 20
private const val TYPE_MAX_STEPS = 7

@Composable
private fun NavPill(item: NavItem, selected: Boolean, showLabel: Boolean, hop: CapsuleHop?, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    val dot = hop != null
    // Dot draws the selection capsule once in the row (CapsuleHop), so the pill itself stays clear.
    val background by animateColorAsState(if (selected && !dot) scheme.secondaryContainer else Color.Transparent, motion.effects(), label = "navPill")
    val content = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    Row(
        Modifier
            .height(Spacing.touchTarget)
            .widthIn(min = BarSizes.navItemMinWidth)
            .then(if (hop != null && selected) Modifier.onPlaced { hop.moveTo(it.positionInParent().x, it.size.width.toFloat()) } else Modifier)
            .tourTarget(tourTargetForTab(item.key))
            .clip(GalleryShape.full)
            .background(background)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .padding(horizontal = Spacing.m)
            .then(if (dot) Modifier else Modifier.animateContentSize(motion.spatialFast())),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            if (selected && !dot) item.selectedIcon else item.icon,
            contentDescription = if (showLabel) null else item.label,
            tint = content,
            modifier = Modifier.size(Spacing.icon),
        )
        if (showLabel) {
            Text(
                if (dot) item.label.uppercase() else item.label,
                style = MaterialTheme.typography.labelLarge,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier
                    .padding(start = Spacing.s)
                    .then(if (dot) Modifier.typeIn(item.label.length, selected).clearAndSetSemantics { contentDescription = item.label } else Modifier),
            )
        }
    }
}

/** Reveals a mono label one character at a time when it becomes [selected] (7.D5), by a clip read in draw. */
@Composable
private fun Modifier.typeIn(chars: Int, selected: Boolean): Modifier {
    val motion = LocalMotion.current
    val steps = chars.coerceIn(1, TYPE_MAX_STEPS)
    val typed = remember { Animatable(if (selected) 1f else 0f) }
    LaunchedEffect(selected) {
        when {
            !selected -> typed.snapTo(0f)
            typed.value < 1f -> typed.animateTo(1f, motion.ratchet(steps, steps * TYPE_MS_PER_CHAR))
        }
    }
    return drawWithContent {
        val t = typed.value
        if (t >= 1f) drawContent() else clipRect(right = size.width * t) { this@drawWithContent.drawContent() }
    }
}
