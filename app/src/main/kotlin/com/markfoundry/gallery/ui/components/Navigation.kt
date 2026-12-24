package com.markfoundry.gallery.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.markfoundry.gallery.settings.NavLabels
import com.markfoundry.gallery.ui.theme.Spacing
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
    NavigationBar(modifier, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        for (item in items) {
            val selected = item.key == selectedKey
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(item) },
                icon = { Icon(if (selected) item.selectedIcon else item.icon, contentDescription = if (labels == NavLabels.NEVER) item.label else null) },
                label = if (labels == NavLabels.NEVER) null else ({ Text(item.label) }),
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
    NavigationRail(modifier, containerColor = MaterialTheme.colorScheme.surface) {
        Spacer(Modifier.weight(1f))
        for (item in items) {
            val selected = item.key == selectedKey
            NavigationRailItem(
                selected = selected,
                onClick = { onSelect(item) },
                icon = { Icon(if (selected) item.selectedIcon else item.icon, contentDescription = if (labels == NavLabels.NEVER) item.label else null) },
                label = if (labels == NavLabels.NEVER) null else ({ Text(item.label) }),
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
