package com.markfoundry.gallery.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.settings.NavLabels
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.Spacing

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
private val EDGE_ROOM = 32.dp

/**
 * The floating navigation pill (design 6.2): 64 dp high, `surfaceContainerHigh` at 94%, the level-3 shadow (a 1 dp
 * `outlineVariant` border in pure black). The selected item is a `secondaryContainer` pill with its filled icon and,
 * per [labels], its name; the width change runs on the fast spatial spring. When the pill would be wider than the
 * screen minus 32 dp (very large text) it shows icons only. Items are tabs in a selectable group, and the bar is
 * last in TalkBack order although it draws on top.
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
    Row(
        Modifier
            .then(if (flags.amoled) Modifier else Modifier.shadow(FLOATING_SHADOW, shape, ambientColor = shadow, spotColor = shadow))
            .clip(shape)
            .background(scheme.surfaceContainerHigh.copy(alpha = 0.94f))
            .then(if (flags.amoled) Modifier.border(1.dp, scheme.outlineVariant, shape) else Modifier)
            .height(Spacing.barHeight)
            .padding(Spacing.s)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (item in items) {
            val selected = item.key == selectedKey
            NavPill(item, selected, showsLabel(labels, selected)) { onSelect(item) }
        }
    }
}

@Composable
private fun NavPill(item: NavItem, selected: Boolean, showLabel: Boolean, onClick: () -> Unit) {
    val motion = LocalMotion.current
    val scheme = MaterialTheme.colorScheme
    val background by animateColorAsState(if (selected) scheme.secondaryContainer else Color.Transparent, motion.effects(), label = "navPill")
    val content = if (selected) scheme.onSecondaryContainer else scheme.onSurfaceVariant
    Row(
        Modifier
            .height(Spacing.touchTarget)
            .widthIn(min = 56.dp)
            .clip(GalleryShape.full)
            .background(background)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .padding(horizontal = Spacing.m)
            .animateContentSize(motion.spatialFast()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(
            if (selected) item.selectedIcon else item.icon,
            contentDescription = if (showLabel) null else item.label,
            tint = content,
            modifier = Modifier.size(Spacing.icon),
        )
        if (showLabel) {
            Text(
                item.label,
                style = MaterialTheme.typography.labelLarge,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.padding(start = Spacing.s),
            )
        }
    }
}
