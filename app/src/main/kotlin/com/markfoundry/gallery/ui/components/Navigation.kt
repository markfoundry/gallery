package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.LayoutDirection
import com.markfoundry.gallery.settings.NavLabels
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.tour.tourTarget
import com.markfoundry.gallery.ui.tour.tourTargetForTab
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/** The docked alternative to [FloatingNavBar] (`navBarStyle = DOCKED`): Material's bar on `surfaceContainer`. */
@Composable
fun DockedNavBar(
    items: List<NavItem>,
    selectedKey: String?,
    labels: NavLabels,
    onSelect: (NavItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Dot: a black bar under a hairline, Outlined icons only, mono uppercase labels (DESIGN-DOT 5).
    val dot = LocalUiStyle.current.isDot
    val container = if (dot) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainer
    NavigationBar(modifier.then(if (dot) Modifier.hairline(top = true) else Modifier), containerColor = container) {
        for (item in items) {
            val selected = item.key == selectedKey
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(item) },
                modifier = Modifier.tourTarget(tourTargetForTab(item.key)),
                icon = { Icon(if (selected && !dot) item.selectedIcon else item.icon, contentDescription = if (showsLabel(labels, selected)) null else item.label) },
                label = if (labels == NavLabels.NEVER) null else ({ NavLabel(item.label, dot) }),
                alwaysShowLabel = labels == NavLabels.ALWAYS,
                colors = NavigationBarItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer),
            )
        }
    }
}

/**
 * The rail for medium and expanded windows (design 4.5 and 6.2): 80 dp at the start edge, items centred vertically,
 * the Settings gear pinned at the bottom when [onSettings] is given.
 */
@Composable
fun NavRail(
    items: List<NavItem>,
    selectedKey: String?,
    labels: NavLabels,
    onSelect: (NavItem) -> Unit,
    modifier: Modifier = Modifier,
    onSettings: (() -> Unit)? = null,
) {
    val dot = LocalUiStyle.current.isDot
    NavigationRail(modifier.then(if (dot) Modifier.hairline(top = false) else Modifier), containerColor = MaterialTheme.colorScheme.surface) {
        Spacer(Modifier.weight(1f))
        for (item in items) {
            val selected = item.key == selectedKey
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(item) },
                modifier = Modifier.tourTarget(tourTargetForTab(item.key)),
                icon = { Icon(if (selected && !dot) item.selectedIcon else item.icon, contentDescription = if (showsLabel(labels, selected)) null else item.label) },
                label = if (labels == NavLabels.NEVER) null else ({ NavLabel(item.label, dot) }),
                alwaysShowLabel = labels == NavLabels.ALWAYS,
                colors = NavigationRailItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.secondaryContainer),
            )
        }
        Spacer(Modifier.weight(1f))
        if (onSettings != null) {
            ToolbarIconButton(ToolbarAction("Settings", Icons.Outlined.Settings, onSettings), modifier = Modifier.padding(bottom = Spacing.m))
        }
    }
}

/**
 * Window insets for a top bar on a screen that can sit beside the [NavRail]. On any width but compact the rail already
 * covers a start cutout, so the bar keeps only its top and end insets and its title lines up with the content. Once
 * the shell consumes that start inset next to the rail, this can return the default everywhere.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun topBarInsets(): WindowInsets = if (LocalWidthClass.current != WidthClass.COMPACT) {
    TopAppBarDefaults.windowInsets.only(WindowInsetsSides.Top + WindowInsetsSides.End)
} else {
    TopAppBarDefaults.windowInsets
}

/**
 * Opens Settings. Provided by the shell on tab roots of compact windows; null where the gear lives elsewhere (the
 * rail) or nowhere (pushed screens).
 */
val LocalOpenSettings = staticCompositionLocalOf<(() -> Unit)?> { null }

/** The gear for a tab root's top bar (design 4.2). Draws nothing where the shell does not offer Settings. */
@Composable
fun SettingsButton(modifier: Modifier = Modifier) {
    val open = LocalOpenSettings.current ?: return
    ToolbarIconButton(ToolbarAction("Settings", Icons.Outlined.Settings, open), modifier = modifier)
}

/** Taps on the tab that is already selected (design 4.4: its list scrolls to the top). */
@Stable
class TabReselects {
    private val events = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val flow: Flow<String> get() = events

    fun emit(key: String) {
        events.tryEmit(key)
    }
}

val LocalTabReselects = staticCompositionLocalOf { TabReselects() }

/** Runs [action] each time the tab [key] is tapped again while selected; for example `grid.animateScrollToItem(0)`. */
@Composable
fun OnTabReselected(key: String, action: suspend () -> Unit) {
    val reselects = LocalTabReselects.current
    val latest by rememberUpdatedState(action)
    LaunchedEffect(reselects, key) { reselects.flow.collect { if (it == key) latest() } }
}

/** A bar label; Dot shows it in mono capitals but speaks it as written. */
@Composable
private fun NavLabel(label: String, dot: Boolean) {
    if (dot) Text(label.uppercase(), Modifier.clearAndSetSemantics { contentDescription = label }) else Text(label)
}

/** The Dot hairline (1 dp `outlineVariant`) along the [top] edge of a docked bar, or the end edge of a rail. */
@Composable
private fun Modifier.hairline(top: Boolean): Modifier {
    val color = MaterialTheme.colorScheme.outlineVariant
    return drawWithContent {
        drawContent()
        val w = DotSizes.outline.toPx()
        if (top) {
            drawLine(color, Offset(0f, w / 2), Offset(size.width, w / 2), w)
        } else {
            val x = if (layoutDirection == LayoutDirection.Ltr) size.width - w / 2 else w / 2
            drawLine(color, Offset(x, 0f), Offset(x, size.height), w)
        }
    }
}
