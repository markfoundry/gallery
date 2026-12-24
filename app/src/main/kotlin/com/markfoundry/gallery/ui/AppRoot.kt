package com.markfoundry.gallery.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaManage
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.StartTab
import com.markfoundry.gallery.ui.albums.AlbumDetailScreen
import com.markfoundry.gallery.ui.albums.AlbumsTab
import com.markfoundry.gallery.ui.albums.CollectionScreen
import com.markfoundry.gallery.ui.common.AccessBanners
import com.markfoundry.gallery.ui.common.CenterMessage
import com.markfoundry.gallery.ui.common.PermissionPrompt
import com.markfoundry.gallery.ui.library.PhotosTab
import com.markfoundry.gallery.ui.search.SearchTab
import com.markfoundry.gallery.ui.settings.SettingsScreen
import com.markfoundry.gallery.ui.viewer.ViewerScreen

private object Route {
    const val PHOTOS = "photos"
    const val ALBUMS = "albums"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val ALBUM = "album/{key}"
    const val COLLECTION = "collection/{kind}"
    const val VIEWER = "viewer"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Route.PHOTOS, "Photos", Icons.Outlined.PhotoLibrary),
    Tab(Route.ALBUMS, "Albums", Icons.Outlined.PhotoAlbum),
    Tab(Route.SEARCH, "Search", Icons.Outlined.Search),
    Tab(Route.SETTINGS, "Settings", Icons.Outlined.Settings),
)

/**
 * The shell: bottom tabs, navigation, access prompts. Screens get the shared [LibraryViewModel] and
 * open the viewer with `onOpen(list, index)`; they never navigate to it themselves.
 */
@Composable
fun AppRoot(settings: AppSettings, onSettings: ((AppSettings) -> AppSettings) -> Unit) {
    val context = LocalContext.current
    val vm: LibraryViewModel = viewModel()
    val access by vm.access.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val canManage by vm.canManageMedia.collectAsStateWithLifecycle()
    val session by vm.viewer.collectAsStateWithLifecycle()

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }
    // Access can change in system settings and photos change while we are away.
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose {}
    }
    val actions = rememberMediaActions(onChanged = vm::refresh)

    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val startRoute = remember {
        when (settings.startTab) {
            StartTab.PHOTOS -> Route.PHOTOS
            StartTab.ALBUMS -> Route.ALBUMS
            StartTab.SEARCH -> Route.SEARCH
        }
    }

    fun open(list: List<MediaItem>, index: Int) {
        vm.openViewer(list, index)
        nav.navigate(Route.VIEWER)
    }

    // The viewer's list can empty out (last photo trashed): leave it.
    LaunchedEffect(session, route) {
        if (session == null && route == Route.VIEWER) nav.popBackStack()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when {
            access == Access.NONE -> PermissionPrompt(onAllow = { request.launch(MediaAccess.permissionsToRequest()) })
            items == null -> CenterMessage("Loading your library...")
            else -> {
                val showBars = route != Route.VIEWER
                val askManage = MediaManage.supported() && !canManage && !settings.manageMediaPrompted
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets(0),
                    bottomBar = {
                        if (showBars) {
                            Column {
                                AccessBanners(
                                    partialAccess = access == Access.PARTIAL,
                                    askManageMedia = askManage,
                                    onSelectMore = { request.launch(MediaAccess.permissionsToRequest()) },
                                    onAllowManage = {
                                        onSettings { it.copy(manageMediaPrompted = true) }
                                        context.startActivity(MediaManage.settingsIntent(context))
                                    },
                                    onNotNow = { onSettings { it.copy(manageMediaPrompted = true) } },
                                )
                                NavigationBar {
                                    for (tab in tabs) {
                                        NavigationBarItem(
                                            selected = backStack?.destination?.hierarchy?.any { it.route == tab.route } == true ||
                                                (tab.route == Route.ALBUMS && route?.startsWith("album") == true) ||
                                                (tab.route == Route.ALBUMS && route?.startsWith("collection") == true),
                                            onClick = {
                                                nav.navigate(tab.route) {
                                                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                                    launchSingleTop = true
                                                    restoreState = true
                                                }
                                            },
                                            icon = { Icon(tab.icon, contentDescription = null) },
                                            label = { Text(tab.label) },
                                        )
                                    }
                                }
                            }
                        }
                    },
                ) { padding ->
                    NavHost(
                        navController = nav,
                        startDestination = startRoute,
                        modifier = Modifier.padding(bottom = padding.calculateBottomPadding()),
                    ) {
                        composable(Route.PHOTOS) { PhotosTab(vm, settings, actions, ::open, onSettings) }
                        composable(Route.ALBUMS) {
                            AlbumsTab(
                                vm, settings,
                                onOpenAlbum = { nav.navigate("album/${android.net.Uri.encode(it)}") },
                                onOpenCollection = { nav.navigate("collection/${it.name}") },
                            )
                        }
                        composable(Route.SEARCH) { SearchTab(vm, settings, actions, ::open) }
                        composable(Route.SETTINGS) { SettingsScreen(settings, onSettings, vm) }
                        composable(Route.ALBUM, arguments = listOf(navArgument("key") { type = NavType.StringType })) { entry ->
                            val key = entry.arguments?.getString("key").orEmpty()
                            AlbumDetailScreen(vm, settings, actions, key, ::open, onBack = { nav.popBackStack() })
                        }
                        composable(Route.COLLECTION, arguments = listOf(navArgument("kind") { type = NavType.StringType })) { entry ->
                            val kind = CollectionKind.entries.firstOrNull { it.name == entry.arguments?.getString("kind") } ?: CollectionKind.FAVORITES
                            CollectionScreen(vm, settings, actions, kind, ::open, onBack = { nav.popBackStack() })
                        }
                        composable(Route.VIEWER) {
                            ViewerScreen(vm, settings, onSettings, actions, onClose = {
                                vm.closeViewer()
                                nav.popBackStack()
                            })
                        }
                    }
                }
            }
        }
    }
}
