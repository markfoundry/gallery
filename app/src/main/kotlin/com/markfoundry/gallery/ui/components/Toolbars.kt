package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingToolbarColors
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.BarSizes
import com.markfoundry.gallery.ui.theme.DotPalette
import com.markfoundry.gallery.ui.theme.ErrorOnBlack
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalThemeFlags
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot

/** The least width of a More menu: its longest label ("Convert to HEIC...") no longer touches the edge (core-15). */
internal val MenuMinWidth: Dp = Spacing.menuMinWidth

/** One toolbar action. [destructive] draws it in the error colour ("Delete permanently"); moving to Trash is not. */
@Immutable
data class ToolbarAction(
    val label: String,
    val icon: ImageVector,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    /** Dot only: draw the icon in the signal red (a favourite that is on, DESIGN-DOT 5). */
    val signal: Boolean = false,
    /** A test tag for the button itself ([ScreenToolbar]); null for none. */
    val testTag: String? = null,
)

/** The actions shown as icon buttons and the ones that go in the overflow menu. */
data class ToolbarSplit(val visible: List<ToolbarAction>, val overflow: List<ToolbarAction>)

/** Up to [maxIcons] icon buttons; with more actions, the first [maxIcons] show and the rest go to the overflow, last. */
fun splitActions(actions: List<ToolbarAction>, maxIcons: Int): ToolbarSplit =
    if (actions.size <= maxIcons) ToolbarSplit(actions, emptyList()) else ToolbarSplit(actions.take(maxIcons), actions.drop(maxIcons))

/**
 * The selection toolbar (design 6.3): `primaryContainer`, a filled leading button with a label ([primary]), then up
 * to four icon buttons with tooltips, overflow last. Show it through `BarToolbar` so it takes the bottom slot.
 */
@Composable
fun SelectionToolbar(primary: ToolbarAction, actions: List<ToolbarAction>, modifier: Modifier = Modifier) {
    val split = splitActions(actions, maxIcons = 4)
    val scheme = MaterialTheme.colorScheme
    // Dot (DESIGN-DOT 5): the inverted capsule at full strength, its leading button inverted again (black on white).
    val dot = LocalUiStyle.current.isDot
    val colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(
        toolbarContainerColor = if (dot) scheme.primaryContainer else scheme.primaryContainer.copy(alpha = 0.94f),
    )
    GalleryFloatingToolbar(colors, modifier) {
        Button(
            onClick = primary.onClick,
            enabled = primary.enabled,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (dot) scheme.onPrimaryContainer else scheme.primary,
                contentColor = if (dot) scheme.primaryContainer else scheme.onPrimary,
            ),
        ) {
            Icon(primary.icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Text(dotCase(primary.label), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
        for (a in split.visible) ToolbarIconButton(a, colors.toolbarContentColor)
        if (split.overflow.isNotEmpty()) OverflowButton(split.overflow, colors.toolbarContentColor)
    }
}

// A charcoal pill on the BLACK viewer: white 14% over black (the two allowed literals), 94% opaque.
private val ViewerPill = Color.White.copy(alpha = 0.14f).compositeOver(Color.Black).copy(alpha = 0.94f)
private val ViewerPillHairline = Color.White.copy(alpha = 0.18f)

// Dot: the viewer toolbar is pure black with a #3D3D3D outline (white 24% over black).
private val DotViewerHairline = Color.White.copy(alpha = 0.24f)

/**
 * The viewer's toolbar (design 6.3): a floating pill like the navigation bar, five icon buttons (more go to an
 * overflow). On the BLACK viewer ([onBlack]) it is a charcoal pill with a hairline so it stays visible; on a THEME
 * background it is `surfaceContainerHigh`.
 */
@Composable
fun ViewerToolbar(actions: List<ToolbarAction>, onBlack: Boolean, modifier: Modifier = Modifier) {
    val split = splitActions(actions, maxIcons = 6)
    val dot = LocalUiStyle.current.isDot
    val colors = if (onBlack) {
        FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = if (dot) Color.Black else ViewerPill, toolbarContentColor = Color.White)
    } else {
        // Dot: the surface (black or white) with the outline, not a tonal fill.
        FloatingToolbarDefaults.standardFloatingToolbarColors(
            toolbarContainerColor = if (dot) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
    val hairline = when {
        !onBlack -> null
        dot -> DotViewerHairline
        else -> ViewerPillHairline
    }
    val signal = if (onBlack) Color(DotPalette.SIGNAL_DARK) else MaterialTheme.colorScheme.error
    // Delete permanently on the charcoal pill: the dark scheme's red, not the light scheme's, which is dim on it (core-7).
    val destructive = if (!onBlack) Color.Unspecified else if (dot) signal else Color(ErrorOnBlack)
    GalleryFloatingToolbar(colors, modifier, border = !onBlack, hairline = hairline) {
        for (a in split.visible) ToolbarIconButton(a, if (dot && a.signal) signal else colors.toolbarContentColor, destructiveTint = destructive)
        if (split.overflow.isNotEmpty()) OverflowButton(split.overflow, colors.toolbarContentColor)
    }
}

/**
 * A screen's own bottom actions (Trash, Cleanup): one or two labelled buttons on the standard toolbar colours. [onBlack]: over the black
 * viewer, in the viewer toolbar's charcoal pill with a hairline (pure black with the Dot hairline under Dot), white content.
 */
@Composable
fun ScreenToolbar(actions: List<ToolbarAction>, modifier: Modifier = Modifier, onBlack: Boolean = false) {
    val dot = LocalUiStyle.current.isDot
    val colors = when {
        onBlack -> FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = if (dot) Color.Black else ViewerPill, toolbarContentColor = Color.White)
        // Dot: the surface with the outline (GalleryFloatingToolbar draws it), not the tonal container.
        dot -> FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = MaterialTheme.colorScheme.surface)
        else -> FloatingToolbarDefaults.standardFloatingToolbarColors()
    }
    val hairline = when {
        !onBlack -> null
        dot -> DotViewerHairline
        else -> ViewerPillHairline
    }
    GalleryFloatingToolbar(colors, modifier, border = !onBlack, hairline = hairline) {
        for (a in actions.take(2)) {
            TextButton(
                onClick = a.onClick,
                modifier = if (a.testTag != null) Modifier.testTag(a.testTag) else Modifier,
                enabled = a.enabled,
                contentPadding = ButtonDefaults.TextButtonWithIconContentPadding,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = if (a.destructive) MaterialTheme.colorScheme.error else colors.toolbarContentColor,
                ),
            ) {
                Icon(a.icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Text(dotCase(a.label), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
        }
    }
}

/**
 * The one place that calls Material's `HorizontalFloatingToolbar` (design risk 10.4.4): 64 dp, always expanded, the
 * level-3 shadow, or a 1 dp `outlineVariant` border instead in pure black.
 */
@Composable
private fun GalleryFloatingToolbar(
    colors: FloatingToolbarColors,
    modifier: Modifier,
    border: Boolean = true,
    hairline: Color? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val amoled = LocalThemeFlags.current.amoled
    HorizontalFloatingToolbar(
        expanded = true,
        colors = colors,
        shape = GalleryShape.full,
        expandedShadowElevation = if (amoled) 0.dp else FLOATING_SHADOW,
        modifier = when {
            hairline != null -> modifier.border(1.dp, hairline, GalleryShape.full)
            amoled && border -> modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, GalleryShape.full)
            else -> modifier
        },
        content = content,
    )
}

/**
 * An icon-only action with a content description and a long-press tooltip (design 2.8). Every icon-only button in
 * the app should be this. Material's tooltip is still marked experimental in 1.5.0; this is the only opt-in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("ModifierParameter") // style rule only: 57 call sites, and moving modifier first would break the one that passes tint by position
fun ToolbarIconButton(action: ToolbarAction, tint: Color = Color.Unspecified, modifier: Modifier = Modifier, destructiveTint: Color = Color.Unspecified) {
    val content = when {
        action.destructive -> destructiveTint.takeOrElse { MaterialTheme.colorScheme.error }
        tint == Color.Unspecified -> LocalContentColor.current
        else -> tint
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(action.label) } },
        state = rememberTooltipState(),
        modifier = modifier,
    ) {
        IconButton(
            onClick = action.onClick,
            enabled = action.enabled,
            colors = IconButtonDefaults.iconButtonColors(contentColor = content),
        ) {
            Icon(action.icon, contentDescription = action.label)
        }
    }
}

@Composable
private fun OverflowButton(actions: List<ToolbarAction>, tint: Color) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }), tint)
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (a in actions) {
                DropdownMenuItem(
                    text = { Text(a.label, color = if (a.destructive) MaterialTheme.colorScheme.error else Color.Unspecified) },
                    leadingIcon = { Icon(a.icon, contentDescription = null) },
                    enabled = a.enabled,
                    onClick = {
                        open = false
                        a.onClick()
                    },
                    modifier = Modifier.padding(horizontal = Spacing.xs),
                )
            }
        }
    }
}

/** Level 3 of design 2.7: floating bars and toolbars. */
internal val FLOATING_SHADOW = BarSizes.floatingShadow
