package com.markfoundry.gallery.ui.viewer

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.markfoundry.gallery.settings.ViewerBackground
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dottedBorder
import com.markfoundry.gallery.ui.theme.DotPalette
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.ViewerSizes
import com.markfoundry.gallery.ui.theme.isDot

/**
 * Colours for the viewer (design 2.9): white on black scrims for BLACK, theme roles for THEME. [heart] is the filled
 * favourite (white on black, `primary` on the theme); [toolbarOnBlack] picks the viewer toolbar's black container.
 */
@Immutable
internal data class ViewerColors(
    val background: Color,
    val content: Color,
    val contentVariant: Color,
    val scrim: Color,
    val heart: Color,
    val lightIcons: Boolean,
    val toolbarOnBlack: Boolean,
)

@Composable
internal fun viewerColors(background: ViewerBackground): ViewerColors {
    val cs = MaterialTheme.colorScheme
    // Dot: the viewer is always black and the heart is the signal red (DESIGN-DOT 5, "Viewer chrome").
    if (LocalUiStyle.current.isDot) return DotViewerColors
    return when (background) {
        ViewerBackground.BLACK -> ViewerColors(
            background = Color.Black,
            content = Color.White,
            contentVariant = Color.White.copy(alpha = 0.85f),
            scrim = Color.Black,
            heart = Color.White,
            lightIcons = true,
            toolbarOnBlack = true,
        )
        ViewerBackground.THEME -> ViewerColors(
            background = cs.surface,
            content = cs.onSurface,
            contentVariant = cs.onSurfaceVariant,
            scrim = cs.surface,
            heart = cs.primary,
            lightIcons = cs.surface.luminance() < 0.5f,
            toolbarOnBlack = false,
        )
    }
}

private val DotViewerColors = ViewerColors(
    background = Color.Black,
    content = Color.White,
    contentVariant = Color.White.copy(alpha = 0.85f),
    scrim = Color.Black,
    heart = Color(DotPalette.SIGNAL_DARK),
    lightIcons = true,
    toolbarOnBlack = true,
)

/** Top scrim: 58% to 0% over 132 dp. Bottom: 0% to 60% over 150 dp (design 2.9). */
internal val TOP_SCRIM_HEIGHT = ViewerSizes.topScrim
internal val BOTTOM_SCRIM_HEIGHT = ViewerSizes.bottomScrim
/** The viewer top bar below the status bar (design 6.1). */
internal val VIEWER_TOP_BAR_HEIGHT = ViewerSizes.topBar

internal fun topScrim(colors: ViewerColors) = Brush.verticalGradient(listOf(colors.scrim.copy(alpha = 0.58f), colors.scrim.copy(alpha = 0f)))
internal fun bottomScrim(colors: ViewerColors) = Brush.verticalGradient(listOf(colors.scrim.copy(alpha = 0f), colors.scrim.copy(alpha = 0.6f)))

/** The video's own picture runs behind its seek and control rows, above the bottom scrim: a pill keeps the white time labels readable on any video (core-5). */
internal fun Modifier.videoControlsBacking(colors: ViewerColors): Modifier =
    padding(horizontal = Spacing.s)
        .background(colors.scrim.copy(alpha = VIDEO_CONTROLS_BACKING_ALPHA), GalleryShape.l)
        .padding(vertical = Spacing.xs)

internal const val VIDEO_CONTROLS_BACKING_ALPHA = 0.6f

@Immutable
private data class TitleLines(val title: String, val subtitle: String, val page: Int, val itemId: Long)

/** A menu entry of the top bar's More menu; [enabled] false greys it out (an action this item cannot take). */
@Immutable
internal data class MenuEntry(val label: String, val icon: ImageVector, val enabled: Boolean = true, val onClick: () -> Unit)

/**
 * The viewer top bar (design 5.7 and 6.1): back, the two-line title (date, then time and place), the favourite toggle
 * and More. Padded by the status bar even while it is hidden, so nothing jumps when the chrome comes back. [favorite]
 * is null for items in the trash (no heart there).
 */
@Composable
internal fun ViewerTopBar(
    title: String,
    subtitle: String,
    /** The page shown; when it changes the title rolls in from the side the user paged towards. */
    page: Int,
    itemId: Long,
    colors: ViewerColors,
    favorite: Boolean?,
    menu: List<MenuEntry>,
    onBack: () -> Unit,
    onFavorite: () -> Unit,
    modifier: Modifier = Modifier,
    /** Tapping the date and time opens Details (U02); null leaves the title as plain text. */
    onTitle: (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBarsIgnoringVisibility.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .height(VIEWER_TOP_BAR_HEIGHT)
            .padding(start = Spacing.xs, end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack), colors.content)
        val motion = LocalMotion.current
        val dot = LocalUiStyle.current.isDot
        AnimatedContent(
            targetState = TitleLines(title, subtitle, page, itemId),
            contentKey = { it.itemId },
            transitionSpec = {
                val dir = ViewerMotion.rollDirection(initialState.page, targetState.page)
                if (motion.reduced || dir == 0) {
                    fadeIn(motion.effects()) togetherWith fadeOut(motion.effects())
                } else {
                    // Design 7.8 counters: slide half a line and fade.
                    (slideInVertically(motion.effects()) { dir * it / 2 } + fadeIn(motion.effects())) togetherWith
                        (slideOutVertically(motion.effects()) { -dir * it / 2 } + fadeOut(motion.effectsFast()))
                }.using(SizeTransform(clip = false))
            },
            contentAlignment = Alignment.CenterStart,
            label = "viewerTitle",
            modifier = Modifier
                .weight(1f)
                // The whole bar height is the target; the text stays centred in it.
                .then(if (onTitle != null) Modifier.fillMaxHeight().clip(GalleryShape.s).clickable(role = Role.Button, onClickLabel = "Details", onClick = onTitle) else Modifier)
                .padding(start = Spacing.xs)
                .semantics(mergeDescendants = true) { heading() },
        ) { lines ->
            Column {
                if (dot) {
                    // Dot: mono capitals, 13 sp and 11 sp, spoken as written.
                    val t = MaterialTheme.typography.labelLarge
                    Text(
                        ViewerText.dotLine(lines.title),
                        style = t.copy(fontSize = DOT_TITLE_SIZE, fontWeight = FontWeight.SemiBold),
                        color = colors.content,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { contentDescription = lines.title },
                    )
                    if (lines.subtitle.isNotEmpty()) {
                        Text(
                            ViewerText.dotLine(lines.subtitle),
                            style = t.copy(fontSize = DOT_SUBTITLE_SIZE, fontWeight = FontWeight.Medium),
                            color = colors.contentVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { contentDescription = lines.subtitle },
                        )
                    }
                    return@Column
                }
                Text(
                    lines.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (lines.subtitle.isNotEmpty()) {
                    Text(lines.subtitle, style = MaterialTheme.typography.bodySmall, color = colors.contentVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (favorite != null) FavoriteButton(favorite, colors, onFavorite)
        if (menu.isNotEmpty()) MoreMenu(menu, colors)
    }
}

/** The heart: Outlined / Filled, scales 1 to 1.3 to 1 on the fast spatial spring when it changes (design 5.7, 7.8). */
@Composable
private fun FavoriteButton(favorite: Boolean, colors: ViewerColors, onToggle: () -> Unit) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    val tint by animateColorAsState(if (favorite) colors.heart else colors.content, motion.effects(), label = "heartTint")
    val scale = remember { Animatable(1f) }
    var seen by remember { mutableStateOf(favorite) }
    LaunchedEffect(favorite) {
        if (seen == favorite) return@LaunchedEffect
        seen = favorite
        if (motion.reduced) return@LaunchedEffect
        scale.animateTo(1.3f, motion.spatialFast())
        scale.animateTo(1f, motion.spatialFast())
    }
    ToolbarIconButton(
        ToolbarAction(
            if (favorite) "Remove from Favourites" else "Add to Favourites",
            if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            {
                haptics.perform(if (favorite) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
                onToggle()
            },
        ),
        tint = tint,
        modifier = Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
    )
}

@Composable
private fun MoreMenu(entries: List<MenuEntry>, colors: ViewerColors) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }), colors.content)
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.widthIn(min = com.markfoundry.gallery.ui.components.MenuMinWidth),
            shape = GalleryShape.m,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            for (e in entries) {
                DropdownMenuItem(
                    text = { Text(e.label) },
                    leadingIcon = { Icon(e.icon, contentDescription = null) },
                    enabled = e.enabled,
                    onClick = {
                        open = false
                        e.onClick()
                    },
                    modifier = Modifier.heightIn(min = Spacing.touchTarget),
                )
            }
        }
    }
}

/** The row of overlay chips under the top bar (design 5.7): only the ones that apply to the item. */
@Composable
internal fun ChipRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.padding(horizontal = Spacing.m),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/**
 * Overlay chip (design 6.4): 30 dp high, black 50%, white labelMedium, 18 dp icon. Read-only unless [onClick].
 * Dot: a black chip becomes black 45% inside a dotted white outline; a coloured one (days left, urgent) keeps its fill.
 */
@Composable
internal fun OverlayChip(
    text: String,
    icon: ImageVector?,
    modifier: Modifier = Modifier,
    container: Color = Color.Black.copy(alpha = 0.5f),
    content: Color = Color.White,
    leading: (@Composable () -> Unit)? = null,
) {
    val dotted = LocalUiStyle.current.isDot && container == Color.Black.copy(alpha = container.alpha)
    Row(
        modifier
            .heightIn(min = OVERLAY_CHIP_HEIGHT)
            .then(if (dotted) Modifier.background(DotChipBlack, CircleShape).dottedBorder(Color.White, CircleShape) else Modifier.background(container, CircleShape))
            .padding(start = Spacing.s, end = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs + 1.dp),
    ) {
        when {
            leading != null -> leading()
            icon != null -> Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(OVERLAY_CHIP_ICON))
        }
        Text(dotCase(text), style = MaterialTheme.typography.labelMedium, color = content, maxLines = 1)
    }
}

internal val OVERLAY_CHIP_HEIGHT = ViewerSizes.overlayChip
private val DotChipBlack = Color.Black.copy(alpha = 0.45f)
private val DOT_TITLE_SIZE = 13.sp
private val DOT_SUBTITLE_SIZE = 11.sp
internal val OVERLAY_CHIP_ICON = ViewerSizes.overlayChipIcon

/**
 * Hides the status and navigation bars with the chrome (they come back with a swipe), and keeps their icons readable
 * ([lightIcons] on a dark viewer). Shared by the library viewer and the Vault's.
 */
@Composable
internal fun ViewerSystemBars(visible: Boolean, lightIcons: Boolean) {
    val view = LocalView.current
    val activity = LocalActivity.current ?: return
    val controller = remember(activity) { WindowCompat.getInsetsController(activity.window, view) }
    DisposableEffect(controller) {
        val status = controller.isAppearanceLightStatusBars
        val nav = controller.isAppearanceLightNavigationBars
        val behavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = behavior
            controller.isAppearanceLightStatusBars = status
            controller.isAppearanceLightNavigationBars = nav
        }
    }
    // Every recomposition: the app theme sets these too, and the viewer must win while it is open.
    SideEffect {
        controller.isAppearanceLightStatusBars = !lightIcons
        controller.isAppearanceLightNavigationBars = !lightIcons
    }
    LaunchedEffect(visible) {
        if (visible) controller.show(WindowInsetsCompat.Type.systemBars()) else controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}
