package com.markfoundry.gallery.ui

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.markfoundry.gallery.AppLaunch // cloudlib
import com.markfoundry.gallery.backup.BackupAuto // usbbackup
import com.markfoundry.gallery.backup.BackupLibrary // usbbackup
import com.markfoundry.gallery.ui.cloudgrid.CloudGridViewerEntry
import com.markfoundry.gallery.ui.components.dot.ShutterRoutes
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotShutter
import com.markfoundry.gallery.ui.components.dot.dotShutterEnter
import com.markfoundry.gallery.ui.components.dot.dotShutterExit
import com.markfoundry.gallery.ui.components.dot.rememberDotShutter
import com.markfoundry.gallery.ui.components.dot.shutterApplies
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.CleanupEngine
import com.markfoundry.gallery.domain.BlurredCopies
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.domain.CollectionKind
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.NavBarStyle
import com.markfoundry.gallery.settings.Page
import com.markfoundry.gallery.settings.StartTab
import com.markfoundry.gallery.settings.TabNames
import com.markfoundry.gallery.ui.albums.AlbumDetailScreen
import com.markfoundry.gallery.ui.albums.AlbumHubSheets
import com.markfoundry.gallery.ui.albums.AllAlbumsScreen
import com.markfoundry.gallery.ui.albums.LocalAlbumHub
import com.markfoundry.gallery.ui.backup.BackUpSelectedDialogs
import com.markfoundry.gallery.ui.backup.LocalBackUpSelected
import com.markfoundry.gallery.ui.backup.rememberBackUpSelected
import com.markfoundry.gallery.ui.albums.rememberAlbumHub
import com.markfoundry.gallery.ui.albums.CollectionScreen
import com.markfoundry.gallery.ui.albums.HiddenAlbumsScreen
import com.markfoundry.gallery.ui.cleanup.CleanupScreen
import com.markfoundry.gallery.ui.cloudlib.CLOUD_START_FILTER
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryEntry
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryGate
import com.markfoundry.gallery.ui.cloudlib.CloudViewerEntry
import com.markfoundry.gallery.ui.cloudlib.openCloudViewer
import com.markfoundry.gallery.ui.albums.UtilitiesTab
import com.markfoundry.gallery.ui.albums.UtilityToolStatus
import com.markfoundry.gallery.ui.components.BarHost
import com.markfoundry.gallery.ui.components.DockedNavBar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.FloatingNavBar
import com.markfoundry.gallery.ui.components.LocalBarClearance
import com.markfoundry.gallery.ui.components.LocalBarHost
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.LocalNavAnimatedVisibilityScope
import com.markfoundry.gallery.ui.components.LocalOpenSettings
import com.markfoundry.gallery.ui.components.LocalSharedMediaTarget
import com.markfoundry.gallery.ui.components.LocalSharedTransitionScope
import com.markfoundry.gallery.ui.components.SharedMediaTarget
import com.markfoundry.gallery.ui.components.LocalTabReselects
import com.markfoundry.gallery.ui.components.NavItem
import com.markfoundry.gallery.ui.components.NavRail
import com.markfoundry.gallery.ui.components.TabReselects
import com.markfoundry.gallery.ui.components.clearanceFor
import com.markfoundry.gallery.ui.components.rememberBarHostState
import com.markfoundry.gallery.ui.components.rememberHaptics
import com.markfoundry.gallery.ui.library.PhotosTab
import com.markfoundry.gallery.ui.library.TimelineKey
import com.markfoundry.gallery.ui.map.MapEntry // worldmap
import com.markfoundry.gallery.ui.map.MapFocus // worldmap
import com.markfoundry.gallery.ui.editor.EditorScreen
import com.markfoundry.gallery.ui.editor.showSavedCopy
import com.markfoundry.gallery.ui.privacy.PrivateBlur
import com.markfoundry.gallery.ui.privacy.showCopyNote
import com.markfoundry.gallery.ui.memories.MemoriesEntry
import com.markfoundry.gallery.ui.memories.MemoryStrip
import com.markfoundry.gallery.ui.onboarding.LibraryLoading
import com.markfoundry.gallery.ui.onboarding.ManageMediaOffer
import com.markfoundry.gallery.ui.models.SmartFeaturesRow
import com.markfoundry.gallery.ui.onboarding.PartialAccessBanner
import com.markfoundry.gallery.ui.onboarding.PermissionGate
import com.markfoundry.gallery.ui.onboarding.SmartFeaturesGate
import com.markfoundry.gallery.ui.onboarding.rememberOnboarding
import com.markfoundry.gallery.ui.people.PeopleEntry
import com.markfoundry.gallery.ui.people.personRoute
import com.markfoundry.gallery.ui.people.rememberPeopleToolStatus
import com.markfoundry.gallery.ui.tour.LocalTourTargets
import com.markfoundry.gallery.ui.tour.TourFlow
import com.markfoundry.gallery.ui.tour.TourOfferRow
import com.markfoundry.gallery.ui.tour.TourOverlay
import com.markfoundry.gallery.ui.tour.TourPhase
import com.markfoundry.gallery.ui.tour.TourStop
import com.markfoundry.gallery.ui.tour.TourTargets
import com.markfoundry.gallery.ui.tour.rememberTourController
import com.markfoundry.gallery.ui.tour.tourStopsNow
import com.markfoundry.gallery.ui.vault.VaultEntry
import com.markfoundry.gallery.ui.search.SearchTab
import com.markfoundry.gallery.ui.settings.SettingsScreen
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.MotionTokens
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.viewer.ViewerPop
import com.markfoundry.gallery.ui.viewer.ViewerRestore
import com.markfoundry.gallery.ui.viewer.ViewerScreen
import com.markfoundry.gallery.ui.viewer.viewerOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.markfoundry.gallery.ui.tags.TagsEntry // tags
import com.markfoundry.gallery.ui.tags.rememberTagReconcile // tags
import com.markfoundry.gallery.ui.backup.BackupEntry // usbbackup
import com.markfoundry.gallery.ui.drives.DriveStart
import com.markfoundry.gallery.ui.drives.DrivesEntry // usbbackup
import com.markfoundry.gallery.ui.stats.StatsEntry // statsblur
import com.markfoundry.gallery.ui.freeup.FreeUpEntry // freeup
import com.markfoundry.gallery.ui.freeup.FreedEntry // freeup

/** Every route of design 4.3. Names that existed before stay; `albums` is the Utilities tab (once Library). */
object Route {
    const val PHOTOS = "photos"
    const val ALBUMS = "albums"
    const val SEARCH = "search"
    const val SETTINGS = "settings"
    const val SETTINGS_PAGE = "settings/{page}"
    const val ALBUM = "album/{key}"
    const val COLLECTION = "collection/{kind}"
    const val VIEWER = "viewer"
    const val EDITOR = "editor/{id}"
    const val MEMORIES = "memories"
    const val MEMORY = "memory/{id}"
    const val PEOPLE = "people"
    const val PEOPLE_CONSENT = "people/consent"
    const val PERSON = "person/{id}"
    const val PERSON_REVIEW = "person/{id}/review"
    const val VAULT = "vault"
    const val VAULT_SETUP = "vault/setup"
    // polish4: no "vault/import", "vault/export" or "onboarding" routes; the Vault runs its own import and export
    // pages inside VaultEntry and the welcome is PermissionGate, so those stubs were never opened.
    const val CLEANUP = "cleanup"
    const val CLEANUP_KIND = "cleanup/{kind}"
    const val HIDDEN_ALBUMS = "albums/hidden"
    const val ALL_ALBUMS = "albums/all" // tabs-a: Photos > Albums > See all
    const val MAP = "map" // worldmap: Utilities > Map
    const val MAP_AT = "map/at/{lat}/{lon}" // worldmap: a photo's details > the place, on the Map
    const val TAGS = "tags" // tags: Utilities > Tags
    const val TAG = "tag/{id}" // tags: one tag's photos, from a tag chip in a photo's details
    const val STATS = "stats" // statsblur: Utilities > Stats
    const val DRIVES = "drives" // usbbackup: Utilities > Drives and folders
    const val BACKUP = "backup" // usbbackup: Settings > Backup
    const val FREEUP = "freeup" // freeup: Utilities > Cleanup > Free up space
    const val FREED = "freed" // freeup: what Free up space took off this phone
    const val CLOUD_LIBRARY = "cloud-library" // cloudlib: Backup > Cloud library, the bucket's list
    const val CLOUD_VIEWER = "cloud-viewer" // cloudlib: a photo or video of the bucket's list
    const val CLOUD_GRID_VIEWER = "cloud-grid-viewer" // cloud grid: the same viewer, opened from a moved photo's tile in Photos

    /** The three tab roots, in bar order. */
    val tabs = listOf(PHOTOS, ALBUMS, SEARCH)

    /** No bar and no rail: the photo (or the vault) fills the screen. */
    val fullScreen = setOf(VIEWER, EDITOR, VAULT, VAULT_SETUP, CLOUD_VIEWER, CLOUD_GRID_VIEWER) // polish4: stub routes removed; cloudlib: the cloud viewer

    val all = listOf(
        PHOTOS, ALBUMS, SEARCH, SETTINGS, SETTINGS_PAGE, ALBUM, COLLECTION, VIEWER, EDITOR, MEMORIES, MEMORY,
        PEOPLE, PEOPLE_CONSENT, PERSON, PERSON_REVIEW, VAULT, VAULT_SETUP,
        CLEANUP, CLEANUP_KIND, HIDDEN_ALBUMS, // polish4: stub routes removed
        ALL_ALBUMS, // tabs-a
        MAP, MAP_AT, // worldmap
        TAGS, TAG, // tags
        STATS, // statsblur
        DRIVES, BACKUP, // usbbackup
        FREEUP, FREED, // freeup
        CLOUD_LIBRARY, CLOUD_VIEWER, // cloudlib
        CLOUD_GRID_VIEWER, // cloud grid
    )

    fun startOf(tab: StartTab): String = when (tab) {
        StartTab.PHOTOS -> PHOTOS
        StartTab.ALBUMS -> ALBUMS
        StartTab.SEARCH -> SEARCH
    }

    fun isTab(route: String?): Boolean = route in tabs

    /** One tag's photos (`tag/12`). */
    fun tag(id: Long): String = "tag/$id"

    /** The Cleanup review for one category (`cleanup/large`): [CleanupKind.fromRoute] reads the segment back. */
    fun cleanup(kind: CleanupKind): String = "cleanup/${kind.route}"

    /** The tab a screen belongs to, given the tab it was reached from: a tab root is its own; anything else keeps [previous]. */
    fun ownerTab(previous: String, route: String?): String = if (route != null && isTab(route)) route else previous

    /** What a tap on the tab [target] does while the screen is [route], which belongs to the tab [ownerTab]. */
    fun tabStep(target: String, route: String?, ownerTab: String): TabStep = when {
        target == route -> TabStep.RESELECT
        // From a screen pushed on this tab (rail): back to the tab root.
        target == ownerTab -> TabStep.POP_TO_ROOT
        else -> TabStep.SWITCH
    }
}

/** The three things a tap on a bar or rail item can do (design 4.4). */
enum class TabStep { RESELECT, POP_TO_ROOT, SWITCH }

// polish4: StubScreen and stubScreens removed; every route is a built screen.

// worldmap: the Map screen pads its own bottom too (a set of its own, so the one below keeps its line for others to edit).
private val padsItsOwnBottomWorldmap = setOf(Route.MAP, Route.MAP_AT)

/** The bar's and the rail's tabs (layout A): Photos (with the albums under the photos), Utilities, Search. */
internal val navItems = listOf(
    NavItem(Route.PHOTOS, TabNames.PHOTOS, Icons.Outlined.PhotoLibrary, Icons.Filled.PhotoLibrary),
    NavItem(Route.ALBUMS, TabNames.UTILITIES, Icons.Outlined.Handyman, Icons.Filled.Handyman),
    NavItem(Route.SEARCH, TabNames.SEARCH, Icons.Outlined.Search, Icons.Filled.Search),
)

/**
 * Routes whose screen pads itself with `LocalBarClearance.current`, so its content can scroll under the
 * floating bar. Every other non-full-screen route is padded by the shell. A builder adds its route here when its
 * screen applies the clearance.
 */
private val padsItsOwnBottom = setOf(Route.PHOTOS, Route.ALBUMS, Route.SEARCH, Route.ALBUM, Route.COLLECTION, Route.HIDDEN_ALBUMS, Route.ALL_ALBUMS, Route.CLEANUP, Route.CLEANUP_KIND, Route.MEMORIES, Route.MEMORY, Route.TAGS, Route.TAG, Route.STATS, Route.CLOUD_LIBRARY)

/**
 * The shell (design 4): three tabs in the floating bar (or a rail on wide windows), Settings behind the gear, the
 * one bottom slot ([BarHost]), the routes of 4.3 and the shared-element
 * scope for grid to viewer. Screens get the shared [LibraryViewModel] and open the viewer with `onOpen(list, index)`;
 * they never navigate to it themselves.
 */
@Composable
fun AppRoot(
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    // A screen a notification asked for (AppLaunch.ROUTES): opened once the screens are up, then reported as opened.
    launchRoute: String? = null,
    onLaunchRouteOpened: () -> Unit = {},
    // The library item "Open in" of the standalone viewer asked for (AppLaunch.viewerIn): opened in the library's own viewer once the library is there.
    viewerRequest: Long? = null,
    onViewerRequestHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val vm: LibraryViewModel = viewModel()
    val access by vm.access.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val canManage by vm.canManageMedia.collectAsStateWithLifecycle()
    val session by vm.viewer.collectAsStateWithLifecycle()

    val messages = remember { SnackbarHostState() }
    // setupdl: the tour is offered on the first Photos grid and replayed from Settings > About; nothing starts it by itself.
    val tour = rememberTourController()
    val tourTargets = remember { TourTargets() }
    val onboarding = rememberOnboarding(access, canManage, settings, onSettings, messages, onAccessChanged = vm::refresh, tourRunning = tour.running)
    // Access can change in system settings and photos change while we are away (only then does it load again).
    LifecycleResumeEffect(Unit) {
        vm.refreshIfChanged()
        BackupAuto.onAppOpened(context, BackupLibrary.of(vm)) // usbbackup: only does anything when the user turned "when I open the app" on
        onPauseOrDispose {}
    }
    val nav = rememberNavController()
    val actions = rememberMediaActions(
        onChanged = vm::refresh,
        onOpenVault = { nav.navigate(Route.VAULT) { launchSingleTop = true } },
        messages = messages,
    )
    // albums3: the user's own albums, and Add to album / Move and Copy to folder for every screen.
    val albumHub = rememberAlbumHub(vm, actions, messages)
    // "Back up" for a selection or the viewer's item: one line in the shell's snackbar, with the way to the Back up page.
    val backUpSelected = rememberBackUpSelected(vm, messages, onOpenBackup = { nav.navigate(Route.BACKUP) { launchSingleTop = true } })
    // A selection whose work was lost to a kill goes on when the app comes to the front (not one the user stopped).
    LifecycleResumeEffect(backUpSelected) {
        backUpSelected.onAppOpened()
        onPauseOrDispose {}
    }
    rememberTagReconcile(vm) // tags: keeps tags with their photos after a rebuilt library, forgets what has been gone 30 days
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    LaunchedEffect(launchRoute, route) {
        if (launchRoute != null && route != null) {
            // cloudlib: the restore's notification opens the library over the Back up page it is reached from (Back goes there); with no
            // bucket set up the route opens nothing.
            if (AppLaunch.opens(launchRoute) { CloudLibraryGate.shownNow(context) }) {
                if (launchRoute == Route.CLOUD_LIBRARY) nav.navigate(Route.BACKUP) { launchSingleTop = true }
                nav.navigate(launchRoute) { launchSingleTop = true }
            }
            onLaunchRouteOpened()
        }
    }
    val startRoute = remember { Route.startOf(settings.startTab) }
    // The tab the current screen belongs to (the rail highlights it on pushed screens).
    var lastTab by rememberSaveable { mutableStateOf(startRoute) }
    val ownerTab = Route.ownerTab(lastTab, route)
    SideEffect { lastTab = ownerTab }
    val tokens = LocalLookTokens.current
    val rail = LocalWidthClass.current != WidthClass.COMPACT
    val barHost = rememberBarHostState()
    val reselects = remember { TabReselects() }
    val touchExploration = rememberTouchExploration(context)
    val openSettings = remember(nav) { { nav.navigate(Route.SETTINGS) { launchSingleTop = true } } }

    fun open(list: List<MediaItem>, index: Int) {
        vm.openViewer(list, index)
        nav.navigate(Route.VIEWER)
    }

    // The screen is read here, when the item is tapped, not from `route` and `ownerTab` above: the rail's `::selectTab` kept the
    // values of an early composition (route null after a cold start), so Photos did nothing from Library or Search (core-1).
    fun selectTab(item: NavItem) {
        val current = nav.currentBackStackEntry?.destination?.route
        when (Route.tabStep(item.key, current, Route.ownerTab(lastTab, current))) {
            TabStep.RESELECT -> reselects.emit(item.key)
            TabStep.POP_TO_ROOT -> nav.popBackStack(item.key, inclusive = false)
            TabStep.SWITCH -> {
                lastTab = item.key
                nav.navigate(item.key) {
                    popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }
    }

    // The Photos tab by the same rules as tapping it (from a screen pushed on Photos, such as Settings, that is a pop to its root).
    fun showPhotos() {
        if (nav.currentBackStackEntry?.destination?.route != Route.PHOTOS) selectTab(navItems[0])
    }

    // NavPop never empties the stack. Should something else do it, the window would draw nothing and answer nothing: go to Photos.
    LaunchedEffect(nav) {
        var drawn = false
        nav.visibleEntries.collect { shown ->
            if (shown.isNotEmpty()) {
                drawn = true
            } else if (drawn && nav.currentBackStackEntry == null) {
                nav.navigate(startRoute)
                showPhotos()
            }
        }
    }

    // The tour plays over the Photos grid (the effect below brings it there, from Settings too), and the Vault tip over the
    // Utilities tab where the Vault is; it leaves you on Photos.
    val scope = rememberCoroutineScope()
    // Started from a Settings page (About's row, or a search result for it): Done and Skip bring that page back. The page comes
    // from Settings itself and the route from the nav controller at the moment of the tap, not from a callback it remembered.
    var tourReturn by rememberSaveable { mutableStateOf<String?>(null) }
    fun startTour(settingsPage: String? = null) {
        tourReturn = TourFlow.returnTo(nav.currentDestination?.route, settingsPage)
        scope.launch { tour.start(tourStopsNow(context, settings)) }
    }

    fun endTour() {
        onSettings(TourFlow::ended)
        showPhotos()
        tourReturn?.let { target ->
            tourReturn = null
            nav.navigate(Route.SETTINGS) { launchSingleTop = true }
            if (target != Route.SETTINGS) nav.navigate(target)
        }
    }
    val tourStop = (tour.phase as? TourPhase.On)?.state?.stop
    LaunchedEffect(tourStop) {
        when (tourStop) {
            TourStop.VAULT -> if (route != Route.ALBUMS) selectTab(navItems[1])
            TourStop.SEARCH, TourStop.LIFT, TourStop.ZOOM -> showPhotos()
            null -> Unit
        }
        barHost.showBar()
    }

    // The viewer's list can empty out (last photo trashed), or a viewer opened over this one took the session and was popped
    // (ViewerOwner): leave it. After the process was killed the route comes back
    // without its list: reopen it on the item it showed, in the order of the Photos grid, or leave quietly when MediaStore
    // says that item is gone (core-29). Only the confirmed library says so: the saved copy and a first build's first rows
    // may not hold the item yet, and the effect waits for them.
    val confirmed by vm.confirmedItems.collectAsStateWithLifecycle()
    // The viewer on top shows only its own session (ViewerOwner): with another viewer's live (a tab's saved stack came back
    // over a newer viewer, also after the process was killed, or a quick second Back) it has none, and leaves like one whose
    // session ended. (Only for an entry still on the stack: a destroyed one's view models cannot be read.)
    val top = backStack?.takeIf { route == Route.VIEWER && it.lifecycle.currentState.isAtLeast(Lifecycle.State.CREATED) }?.let { viewerOwner(it, vm) }
    // The entry the effect decides for, as this composition saw it: `backStack` is state and may be the next screen after the sort.
    val topId = backStack?.id
    // Also what the effect may pop: never whatever is on top by the time its body runs.
    val topEntry = backStack
    LaunchedEffect(session, topId, route, items, confirmed) {
        val saved = if (route == Route.VIEWER) runCatching { backStack?.savedStateHandle?.get<Long>(ViewerRestore.KEY) }.getOrNull() else null
        when (val step = ViewerRestore.step(route == Route.VIEWER, ViewerPop.shows(top?.held, session, vm.pendingOpening), vm.viewerOpened, saved, items, confirmed)) {
            is ViewerRestore.Step.Open -> {
                val library = items ?: return@LaunchedEffect
                val key = TimelineKey(settings)
                val restored = withContext(Dispatchers.Default) { ViewerRestore.session(step.id, library, key, settings.gridDirection, restored = true) }
                if (!ViewerRestore.stillFor(topId, nav.currentBackStackEntry?.id, vm.viewerOpened)) return@LaunchedEffect
                if (restored == null) {
                    nav.popFrom(topEntry)
                } else {
                    vm.openViewer(restored.items, restored.index, restored = true)
                    // Its viewer's at once, so no other route drawn in the same frame can take it.
                    top?.claim(vm.viewer.value)
                }
            }
            ViewerRestore.Step.Leave -> nav.popFrom(topEntry)
            ViewerRestore.Step.Stay -> Unit
        }
    }
    // "Open in" from the standalone viewer of another app's photo: the library's own viewer on that item, in the grid's order. The
    // request is checked again (full access, a folder that is not private, the item is in the library) because any app can send it.
    LaunchedEffect(viewerRequest, items, confirmed, access) {
        val id = viewerRequest ?: return@LaunchedEffect
        when (ViewerRestore.request(id, access, items, confirmed, PrivateBlur.current)) {
            is ViewerRestore.Step.Open -> {
                val library = items ?: return@LaunchedEffect
                val key = TimelineKey(settings)
                val shown = withContext(Dispatchers.Default) { ViewerRestore.session(id, library, key, settings.gridDirection) }
                // A viewer that is already open keeps its page: close it so this one starts on the item.
                if (nav.currentBackStackEntry?.destination?.route == Route.VIEWER) {
                    nav.popFrom(nav.currentBackStackEntry) { vm.closeViewer() }
                }
                if (shown != null) open(shown.items, shown.index)
                onViewerRequestHandled()
            }
            ViewerRestore.Step.Leave -> onViewerRequestHandled()
            ViewerRestore.Step.Stay -> Unit
        }
    }
    // A request that waits for the library is dropped after ViewerRestore.REQUEST_TTL_MS, or once the user has gone to another screen:
    // it never opens a viewer long after the press.
    val askedOn = remember(viewerRequest) { arrayOfNulls<String>(1) }
    LaunchedEffect(viewerRequest, route) {
        if (viewerRequest == null) return@LaunchedEffect
        if (askedOn[0] == null) askedOn[0] = route
        if (ViewerRestore.stale(askedOn[0], route, 0L)) onViewerRequestHandled()
    }
    LaunchedEffect(viewerRequest) {
        if (viewerRequest == null) return@LaunchedEffect
        delay(ViewerRestore.REQUEST_TTL_MS)
        onViewerRequestHandled()
    }
    // A new screen starts with the bar showing.
    LaunchedEffect(route) { barHost.showBar() }

    val docked = tokens.navBarStyle == NavBarStyle.DOCKED
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // While the smart features step covers the library (an upgrader's launch), TalkBack must not wander into the grid under it.
        Box(Modifier.fillMaxSize().semantics { if (onboarding.state.offerSmartFeatures || tour.running) hideFromAccessibility() }) {
            when {
                access == Access.NONE -> Unit // PermissionGate below shows the welcome.
                items == null -> LibraryLoading()
                else -> CompositionLocalProvider(
                    LocalBarHost provides barHost,
                    // The shell's own padding below; each screen gets the one for its own route (`screen`).
                    LocalBarClearance provides shellClearance(route, barHost.toolbarKey != null),
                    LocalHaptics provides rememberHaptics(settings.haptics),
                    LocalTabReselects provides reselects,
                    LocalOpenSettings provides if (rail) null else openSettings,
                    LocalAlbumHub provides albumHub, // albums3
                    LocalBackUpSelected provides backUpSelected,
                    LocalTourTargets provides tourTargets,
                ) {
                    val fullScreen = route in Route.fullScreen
                    val onTab = Route.isTab(route)
                    val bottom = if (fullScreen || route in padsItsOwnBottom || route in padsItsOwnBottomWorldmap) PaddingValues() else PaddingValues(bottom = LocalBarClearance.current)
                    Row(Modifier.fillMaxSize()) {
                        if (rail && !fullScreen) {
                            NavRail(
                                navItems,
                                selectedKey = ownerTab,
                                labels = tokens.navLabels,
                                onSelect = ::selectTab,
                                onSettings = openSettings,
                            )
                        }
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            Routes(
                                nav, startRoute, settings, onSettings, vm, actions, ::open,
                                messages = messages,
                                onStartTour = { startTour(it) },
                                photosTopContent = {
                                    Column {
                                        SmartFeaturesRow(onOpen = { nav.navigate("settings/${Page.PRIVACY.key}") })
                                        PartialAccessBanner(
                                            visible = onboarding.state.showPartialBanner,
                                            count = items?.size ?: 0,
                                            onSelectMore = onboarding::selectMore,
                                            onAllowAll = onboarding::allowAll,
                                            onHide = onboarding::hidePartialBanner,
                                        )
                                        TourOfferRow(
                                            visible = onboarding.state.offerTourCard(gridShown = items != null),
                                            onTake = { startTour() },
                                            onClose = { onSettings(TourFlow::cardClosed) },
                                        )
                                        MemoryStrip(
                                            vm,
                                            onOpenMemory = { nav.navigate("memory/${android.net.Uri.encode(it)}") },
                                            onSeeAll = { nav.navigate(Route.MEMORIES) },
                                            messages = messages,
                                        )
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .nestedScroll(barHost.nestedScrollConnection)
                                    .padding(bottom)
                                    .consumeWindowInsets(bottom),
                            )
                            BarHost(
                                state = barHost,
                                navBar = if (onTab && !rail) {
                                    {
                                        if (docked) {
                                            DockedNavBar(navItems, route, tokens.navLabels, ::selectTab)
                                        } else {
                                            FloatingNavBar(navItems, route, tokens.navLabels, ::selectTab)
                                        }
                                    }
                                } else {
                                    null
                                },
                                docked = docked,
                                hideOnScroll = tokens.hideBarsOnScroll && !touchExploration,
                                modifier = Modifier.align(Alignment.BottomCenter),
                                above = { SnackbarHost(messages, Modifier.padding(bottom = Spacing.sm)) },
                            )
                            AlbumHubSheets(albumHub, vm) // albums3
                            BackUpSelectedDialogs(backUpSelected)
                        }
                    }
                }
            }
        }
        ManageMediaOffer(
            eligible = onboarding.state.offerManageMedia(gridShown = items != null && Route.isTab(route)),
            onAllow = onboarding::allowManageMedia,
            onNotNow = onboarding::declineManageMedia,
        )
        TourOverlay(
            tour, tourTargets, settings.swipeDownToClose,
            onNext = { if (tour.next()) endTour() },
            onSkip = {
                tour.stop()
                endTour()
            },
        )
        // The smart features step sits under the welcome: on a grant the welcome fades away and shows it, while the library is
        // read behind both. Its Back (Not now) comes after the routes' own handlers, so it wins.
        SmartFeaturesGate(visible = onboarding.state.offerSmartFeatures, onAnswer = onboarding::answerSmartFeatures)
        PermissionGate(
            onboarding.state.welcome,
            // The step is waiting for the welcome to leave: the library is read behind it, so do not hold the welcome for that.
            ready = items != null || onboarding.state.offerSmartFeatures,
            onWelcomeAction = onboarding::onWelcomeAction,
        )
    }
}

/** The navigation host inside the shared-transition scope; every route provides its animated visibility scope. */
@Composable
private fun Routes(
    nav: NavHostController,
    startRoute: String,
    settings: AppSettings,
    onSettings: ((AppSettings) -> AppSettings) -> Unit,
    vm: LibraryViewModel,
    actions: MediaActions,
    open: (List<MediaItem>, Int) -> Unit,
    photosTopContent: @Composable () -> Unit,
    messages: SnackbarHostState,
    onStartTour: (String?) -> Unit,
    modifier: Modifier,
) {
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val sharedTarget = remember { SharedMediaTarget() }
    // Dot: the shutter closes and opens over a push or pop (DESIGN-DOT 7.D7); its blades never take input.
    val dot = LocalUiStyle.current.isDot
    val shutter = rememberDotShutter()
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    val lastRoute = remember { arrayOfNulls<String>(1) }
    // A predictive back gesture pops with the normal animation: no blades after it (review 1225b, P2 11).
    val shutterRoutes = remember { ShutterRoutes() }
    LaunchedEffect(route) {
        val play = shutterRoutes.changed(lastRoute[0], route)
        if (dot && play) shutter.play(motion)
        lastRoute[0] = route
    }
    SharedTransitionLayout(modifier.dotShutter(shutter)) {
        CompositionLocalProvider(LocalSharedTransitionScope provides this, LocalSharedMediaTarget provides sharedTarget) {
            NavHost(
                navController = nav,
                startDestination = startRoute,
                enterTransition = { if (shutters(dot)) dotShutterEnter(motion) else enter(motion) },
                exitTransition = { if (shutters(dot)) dotShutterExit(motion) else exit(motion) },
                popEnterTransition = { if (shutters(dot)) dotShutterEnter(motion) else popEnter(motion) },
                popExitTransition = { if (shutters(dot)) dotShutterExit(motion) else popExit(motion) },
                predictivePopEnterTransition = {
                    shutterRoutes.gesturePop(targetState.destination.route)
                    popEnter(motion)
                },
                predictivePopExitTransition = { popExit(motion) },
            ) {
                screen(Route.PHOTOS) {
                    PhotosTab(
                        vm, settings, actions, open, onSettings, topContent = photosTopContent,
                        // tabs-a: the Albums, Collections and Utilities after the last photo.
                        onOpenAlbum = { nav.navigate("album/${android.net.Uri.encode(it)}") },
                        onOpenCollection = { nav.navigate("collection/${it.name}") },
                        onOpenRoute = { nav.navigate(it) },
                        onOpenCloud = { ids, index -> openCloudViewer(nav, Route.PHOTOS, Route.CLOUD_GRID_VIEWER, ids, index) },
                    )
                }
                screen(Route.ALBUMS) {
                    val context = LocalContext.current
                    val cleanup by remember(context) { CleanupEngine.get(context).state }.collectAsStateWithLifecycle()
                    UtilitiesTab(
                        vm,
                        toolStatus = UtilityToolStatus(people = rememberPeopleToolStatus(), cleanup = cleanup.toolStatus()),
                        onOpenCollection = { nav.navigate("collection/${it.name}") },
                        onOpenRoute = { nav.navigate(it) },
                    )
                }
                screen(Route.SEARCH) { SearchTab(vm, settings, actions, open, onOpenRoute = { nav.navigate(it) }) }
                screen(Route.SETTINGS) { entry -> SettingsScreen(settings, onSettings, vm, onBack = { nav.popFrom(entry) }, onOpenRoute = { nav.navigate(it) }, onStartTour = onStartTour) }
                screen(Route.SETTINGS_PAGE, listOf(navArgument("page") { type = NavType.StringType })) { entry ->
                    SettingsScreen(
                        settings, onSettings, vm,
                        onBack = { nav.popFrom(entry) },
                        startPage = entry.arguments?.getString("page"),
                        onOpenRoute = { nav.navigate(it) },
                        onStartTour = onStartTour,
                    )
                }
                screen(Route.ALBUM, listOf(navArgument("key") { type = NavType.StringType })) { entry ->
                    val key = entry.arguments?.getString("key").orEmpty()
                    AlbumDetailScreen(vm, settings, actions, key, open, onBack = { nav.popFrom(entry) })
                }
                screen(Route.COLLECTION, listOf(navArgument("kind") { type = NavType.StringType })) { entry ->
                    val kind = CollectionKind.entries.firstOrNull { it.name == entry.arguments?.getString("kind") } ?: CollectionKind.FAVORITES
                    CollectionScreen(vm, settings, actions, kind, open, onBack = { nav.popFrom(entry) }, onSettings = onSettings, onOpenRoute = { nav.navigate(it) })
                }
                screen(Route.MAP) { entry -> MapEntry(vm, settings, actions, open, onBack = { nav.popFrom(entry) }, onOpenRoute = { nav.navigate(it) }) } // worldmap
                screen(Route.MAP_AT, listOf(navArgument("lat") { type = NavType.StringType }, navArgument("lon") { type = NavType.StringType })) { entry ->
                    // A place that is not one (an edited link, a bad restore) opens the whole map, as the Utilities tab's row does.
                    val focus = MapFocus.parse(entry.arguments?.getString("lat"), entry.arguments?.getString("lon"))
                    MapEntry(vm, settings, actions, open, onBack = { nav.popFrom(entry) }, onOpenRoute = { nav.navigate(it) }, focus = focus)
                } // worldmap
                screen(Route.TAGS) { entry -> TagsEntry(vm, settings, actions, open, onBack = { nav.popFrom(entry) }) } // tags
                screen(Route.TAG, listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    TagsEntry(vm, settings, actions, open, onBack = { nav.popFrom(entry) }, startTagId = entry.arguments?.getLong("id"))
                }
                screen(Route.STATS) { entry -> StatsEntry(vm, settings, actions, open, onBack = { nav.popFrom(entry) }, onOpenRoute = { nav.navigate(it) }) } // statsblur
                // usbbackup
                screen(Route.DRIVES) { entry ->
                    // Freed up opens a drive at the folder of a copy: the place travels in the entry's own state and is used once.
                    DrivesEntry(
                        vm, settings, onBack = { nav.popFrom(entry) }, onOpenBackup = { nav.navigate(Route.BACKUP) { launchSingleTop = true } },
                        start = DriveStart.of(entry.savedStateHandle.get<ArrayList<String>>(DRIVE_START)),
                        onStartUsed = { entry.savedStateHandle.remove<ArrayList<String>>(DRIVE_START) },
                    )
                }
                screen(Route.BACKUP) { entry ->
                    BackupEntry(
                        vm,
                        onBack = { nav.popFrom(entry) },
                        onOpenDrives = { nav.navigate(Route.DRIVES) { launchSingleTop = true } },
                        onOpenFreeUp = { nav.navigate(Route.FREEUP) { launchSingleTop = true } },
                        onOpenCloudLibrary = { filter ->
                            nav.navigate(Route.CLOUD_LIBRARY) { launchSingleTop = true }
                            if (filter != null) nav.currentBackStackEntry?.savedStateHandle?.set(CLOUD_START_FILTER, filter.name)
                        },
                    )
                }
                // freeup: the Trash requests of Free up space go through the shell's media actions, nothing else.
                screen(Route.FREEUP) { entry ->
                    FreeUpEntry(
                        vm, actions,
                        onBack = { nav.popFrom(entry) },
                        onOpenTrash = { nav.navigate("collection/${CollectionKind.TRASH.name}") { launchSingleTop = true } },
                        onOpenBackup = { nav.navigate(Route.BACKUP) { launchSingleTop = true } },
                        onOpenVault = { nav.navigate(Route.VAULT) { launchSingleTop = true } },
                        onOpenFreed = { nav.navigate(Route.FREED) { launchSingleTop = true } },
                        onOpenDrives = { nav.navigate(Route.DRIVES) { launchSingleTop = true } },
                    )
                }
                screen(Route.FREED) { entry ->
                    FreedEntry(
                        actions,
                        onBack = { nav.popFrom(entry) },
                        onOpenTrash = { nav.navigate("collection/${CollectionKind.TRASH.name}") { launchSingleTop = true } },
                        onOpenDrives = { nav.navigate(Route.DRIVES) { launchSingleTop = true } },
                        onOpenDriveAt = { start ->
                            nav.navigate(Route.DRIVES) { launchSingleTop = true }
                            nav.currentBackStackEntry?.savedStateHandle?.set(DRIVE_START, start.flat())
                        },
                    )
                }
                // cloudlib: one visit of the bucket's list (its view model is the library entry's), only object ids between the two.
                screen(Route.CLOUD_LIBRARY) { entry -> CloudLibraryEntry(entry, nav, settings) }
                screen(Route.CLOUD_VIEWER) { entry -> CloudViewerEntry(entry, nav, settings) }
                screen(Route.CLOUD_GRID_VIEWER) { entry -> CloudGridViewerEntry(entry, nav, settings, vm, actions) }
                screen(Route.HIDDEN_ALBUMS) { entry ->
                    HiddenAlbumsScreen(vm, onOpenAlbum = { nav.navigate("album/${android.net.Uri.encode(it)}") }, onBack = { nav.popFrom(entry) })
                }
                screen(Route.ALL_ALBUMS) { entry ->
                    AllAlbumsScreen(
                        vm, settings, actions,
                        onOpenAlbum = { nav.navigate("album/${android.net.Uri.encode(it)}") },
                        onOpenRoute = { nav.navigate(it) },
                        onBack = { nav.popFrom(entry) },
                    )
                }
                screen(Route.VIEWER) { entry ->
                    val live by vm.viewer.collectAsStateWithLifecycle()
                    // Scoped to this route: it outlives a rotation, and when the route is popped by any way out (the arrow, a drag
                    // down, a system Back) it ends the route's session, so a viewer under this one never shows its photos. It takes
                    // only the session opened for it.
                    val owner = viewerOwner(entry, vm)
                    SideEffect { owner.claim(live) }
                    ViewerScreen(
                        vm, settings, onSettings, actions,
                        session = ViewerPop.shows(owner.held, live, vm.pendingOpening),
                        onShown = { entry.savedStateHandle[ViewerRestore.KEY] = it },
                        onClose = { nav.popFrom(entry) { vm.closeViewer() } },
                        onEdit = { item -> nav.navigate("editor/${item.id}") },
                        onOpenPerson = { id -> nav.navigate(personRoute(id)) { launchSingleTop = true } }, // U07: the viewer stays under the page, so Back returns to the photo (to the grid once a photo opened there took the session)
                        onOpenTag = { id -> nav.navigate(Route.tag(id)) { launchSingleTop = true } }, // U08: the same for a tag chip
                        onOpenVault = { nav.navigate(Route.VAULT) { launchSingleTop = true } }, // blurfix2: the lock for a covered page
                        onShowInFolder = { key ->
                            if (nav.popFrom(entry) { vm.closeViewer() }) nav.navigate("album/${android.net.Uri.encode(key)}")
                        },
                        // The viewer stays under the map, so Back returns to the photo (to the grid once a photo opened there took the session).
                        onShowOnMap = { at -> nav.navigate(at.path()) { launchSingleTop = true } },
                    )
                }
                screen(Route.EDITOR, listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    val id = entry.arguments?.getLong("id")
                    val item by vm.items.collectAsStateWithLifecycle()
                    val target = item?.firstOrNull { it.id == id }
                    if (target != null) {
                        EditorScreen(
                            target, settings = settings, onSettings = onSettings,
                            onClose = { nav.popFrom(entry) },
                            onSaved = { copy ->
                                nav.popFrom(entry)
                                scope.launch {
                                    // blurfix2: a copy of a blurred photo that landed in a folder nothing blurs says so instead of "View".
                                    val note = BlurredCopies.note(target, copy.relativePath, PrivateBlur.current)
                                    if (note != null) {
                                        messages.showCopyNote(note)
                                    } else {
                                        messages.showSavedCopy {
                                            vm.items.value?.firstOrNull { it.id == copy.id }?.let { open(listOf(it), 0) }
                                        }
                                    }
                                }
                            },
                        )
                    } else {
                        EmptyState(Icons.Outlined.Edit, "Photo not found", body = "It may have been moved or deleted.")
                    }
                }
                screen(Route.MEMORIES) { entry -> MemoriesEntry(vm, settings, open, onBack = { nav.popFrom(entry) }, actions = actions) }
                screen(Route.MEMORY, listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                    MemoriesEntry(vm, settings, open, onBack = { nav.popFrom(entry) }, startId = entry.arguments?.getString("id"), actions = actions)
                }
                screen(Route.CLEANUP) { entry -> CleanupScreen(vm, actions, onBack = { nav.popFrom(entry) }, settings = settings, onOpen = open, onOpenFreeUp = { nav.navigate(Route.FREEUP) { launchSingleTop = true } }) }
                screen(Route.CLEANUP_KIND, listOf(navArgument("kind") { type = NavType.StringType })) { entry ->
                    CleanupScreen(
                        vm, actions, onBack = { nav.popFrom(entry) }, settings = settings,
                        startKind = CleanupKind.fromRoute(entry.arguments?.getString("kind")), onOpen = open, onOpenFreeUp = { nav.navigate(Route.FREEUP) { launchSingleTop = true } },
                    )
                }
                // A person's page is the entry's only page: when it closes itself the entry's host goes with it, so it says why on the shell's.
                val sayHere: (String) -> Unit = { message -> scope.launch { messages.showSnackbar(message) } }
                screen(Route.PERSON, listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    PeopleEntry(vm, settings, open, onBack = { nav.popFrom(entry) }, initialPersonId = entry.arguments?.getLong("id"), sayOutside = sayHere)
                }
                screen(Route.PERSON_REVIEW, listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                    PeopleEntry(vm, settings, open, onBack = { nav.popFrom(entry) }, initialPersonId = entry.arguments?.getLong("id"), openReview = true, sayOutside = sayHere)
                }
                for (route in listOf(Route.PEOPLE, Route.PEOPLE_CONSENT)) {
                    screen(route) { entry -> PeopleEntry(vm, settings, open, onBack = { nav.popFrom(entry) }) }
                }
                for (route in listOf(Route.VAULT, Route.VAULT_SETUP)) {
                    screen(route) { entry ->
                        val library by vm.confirmedItems.collectAsStateWithLifecycle()
                        VaultEntry(
                            library.orEmpty(),
                            onClose = { nav.popFrom(entry) },
                            settings = settings,
                            onOpenTrash = {
                                if (nav.popFrom(entry)) nav.navigate("collection/${CollectionKind.TRASH.name}")
                            },
                        )
                    }
                }
            }
        }
    }
}

/** The key under which Freed up hands the Drives entry the folder to open (tree and folder), used once. */
private const val DRIVE_START = "driveStart"

/** A destination that provides its animated visibility scope for shared elements. */
private fun NavGraphBuilder.screen(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable (NavBackStackEntry) -> Unit,
) = composable(route, arguments) { entry ->
    // A screen pads for the bar of its own route, also while it leaves or comes back under another: padded for a pushed
    // screen as it left, Photos at its end scrolled back to fill the room and came back 104 dp short (review tabs-a P2-1).
    CompositionLocalProvider(
        LocalNavAnimatedVisibilityScope provides this,
        LocalBarClearance provides shellClearance(entry.destination.route, LocalBarHost.current.toolbarKey != null),
    ) { content(entry) }
}

/** [clearanceFor] the slot as the shell fills it on [route]: the navigation bar on a tab root (not next to the rail), any [toolbar]. */
@Composable
private fun shellClearance(route: String?, toolbar: Boolean): Dp = clearanceFor(
    toolbar = toolbar,
    navBar = Route.isTab(route) && LocalWidthClass.current == WidthClass.COMPACT,
    docked = LocalLookTokens.current.navBarStyle == NavBarStyle.DOCKED,
    inset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
)

/** Dot swaps pushed screens behind the shutter instead of fading them. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.shutters(dot: Boolean): Boolean =
    dot && shutterApplies(initialState.destination.route, targetState.destination.route)

private fun AnimatedContentTransitionScope<NavBackStackEntry>.betweenTabs(): Boolean =
    Route.isTab(initialState.destination.route) && Route.isTab(targetState.destination.route)

// Tabs cross-fade; a pushed screen fades in growing slightly; going back (and the predictive back preview) shrinks
// the leaving screen towards 0.9 (design 4.4). Reduced motion keeps only short fades.
private fun AnimatedContentTransitionScope<NavBackStackEntry>.enter(m: MotionTokens): EnterTransition =
    if (betweenTabs() || m.reduced) fadeIn(m.effects()) else fadeIn(m.effects()) + scaleIn(m.spatial(), initialScale = 0.96f)

private fun AnimatedContentTransitionScope<NavBackStackEntry>.exit(m: MotionTokens): ExitTransition = fadeOut(m.effectsFast())

// Leaving the viewer: the grid is already drawn beneath it (the dismiss drag and the flight back reveal it), so it must
// not fade in again, and the viewer itself only fades.
private fun AnimatedContentTransitionScope<NavBackStackEntry>.fromViewer() = initialState.destination.route == Route.VIEWER

private fun AnimatedContentTransitionScope<NavBackStackEntry>.popEnter(m: MotionTokens): EnterTransition =
    if (fromViewer()) EnterTransition.None else fadeIn(m.effects())

private fun AnimatedContentTransitionScope<NavBackStackEntry>.popExit(m: MotionTokens): ExitTransition =
    if (fromViewer()) fadeOut(m.effects()) else if (betweenTabs() || m.reduced) fadeOut(m.effects()) else fadeOut(m.effects()) + scaleOut(m.spatial(), targetScale = 0.9f)

/** TalkBack or another touch-exploration service: then bars never hide on scroll (design 8). */
@Composable
private fun rememberTouchExploration(context: Context): Boolean {
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    LifecycleResumeEffect(manager) {
        on = manager?.isTouchExplorationEnabled == true
        onPauseOrDispose {}
    }
    return on
}
