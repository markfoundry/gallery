package com.markfoundry.gallery.ui.map

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.GeoBounds
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.SelectionActionsHost
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.rememberSubtitleFade
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.dot.AssistChip
import com.markfoundry.gallery.ui.components.dot.FilledTonalIconButton
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The `settings/{page}` route of the Privacy page, which lists every permission, its state and why Photos asks. */
internal const val PRIVACY_SETTINGS_ROUTE = "settings/privacy"

/** Where the cluster sheet puts the dot it opened for, as a share of the screen height: above the sheet. */
private const val SHEET_FOCUS = 0.26f

/**
 * The Map (route `map`, opened from the Library): the dot-matrix world with a bright dot for every group of photos
 * taken in one place, pinch and drag to move it, a tap on a dot for its photos. Everything is on this phone: the land
 * is a 129 KB asset, the places are the ones the place index read out of the photos' own files, and nothing is fetched.
 * Pages inside the entry (the photos of one dot, the photos with no place) keep their own back stack; system back pops
 * them, then calls [onBack]. [onOpen] is the shell's viewer opener. With [focus] (a photo's "Show on map") the map opens
 * on that place at [MapMetrics.focusScale] with its dot ringed, instead of fitted to every photo.
 */
@Composable
@Suppress("ModifierParameter") // style rule only: its calls (AppRoot.kt) already name the optional parameters
fun MapEntry(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    onOpenRoute: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    focus: MapFocus? = null,
) {
    val data = rememberMapData(vm, read = true)
    val mask = rememberLandMask()
    var stack by rememberSaveable { mutableStateOf(listOf(PAGE_MAP)) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var forward by remember { mutableStateOf(true) }
    val motion = LocalMotion.current
    val state = rememberSaveable(saver = MapViewState.Saver) { MapViewState(null) }

    fun push(page: String) {
        forward = true
        selected = null
        stack = stack + page
    }

    fun pop() {
        if (stack.size > 1) {
            forward = false
            stack = stack.dropLast(1)
        } else {
            onBack()
        }
    }
    BackHandler(enabled = stack.size > 1) { pop() }

    AnimatedContent(
        stack.last(),
        modifier = modifier,
        transitionSpec = {
            if (motion.reduced) {
                motion.fadeThrough()
            } else if (forward) {
                (fadeIn(motion.effects()) + scaleIn(motion.spatial(), initialScale = PUSH_SCALE)) togetherWith fadeOut(motion.effectsFast())
            } else {
                fadeIn(motion.effects()) togetherWith (fadeOut(motion.effects()) + scaleOut(motion.spatial(), targetScale = POP_SCALE))
            }
        },
        label = "mapStack",
    ) { page ->
        when {
            page == PAGE_NONE -> {
                val sort = settings.sortKey to settings.sortDescending
                val none by produceState<List<MediaItem>?>(null, data, sort) {
                    value = data?.let { d -> withContext(Dispatchers.Default) { noPlaceItems(d, settings) } }
                }
                MapListScreen(
                    title = "No location",
                    subtitle = none?.let { "${SizeFormat.items(it.size)}. Videos are not read for places." },
                    all = none,
                    emptyBody = "Every photo here has a place.",
                    settings = settings, actions = actions, vm = vm, onOpen = onOpen, onBack = ::pop,
                )
            }
            page.startsWith(PAGE_CLUSTER) -> {
                val ref = decodeRef(page.removePrefix(PAGE_CLUSTER))
                val sort = settings.sortKey to settings.sortDescending
                val found by produceState<Lookup?>(null, data, ref, sort) {
                    // Sorted here, off the main thread, once per change: a big dot is tens of thousands of photos.
                    value = if (data == null || ref == null) null else withContext(Dispatchers.Default) {
                        val resolved = resolve(vm, data, ref)
                        Lookup(ref, resolved, resolved?.let { Sorting.apply(it.items, sort.first, sort.second) })
                    }
                }
                val photos = found?.found
                MapListScreen(
                    title = photos?.let { MapText.photos(it.items.size) } ?: "Photos",
                    subtitle = photos?.info?.let { listOfNotNull(it.place, it.dates).joinToString("  ·  ") },
                    all = found?.let { it.sorted ?: emptyList() },
                    emptyBody = "These photos moved or were deleted.",
                    settings = settings, actions = actions, vm = vm, onOpen = onOpen, onBack = ::pop,
                )
            }
            else -> MapScreen(
                vm = vm, data = data, mask = mask, state = state,
                selected = selected?.let(::decodeRef),
                onSelect = { selected = it?.let(::encodeRef) },
                onOpenCluster = { push(PAGE_CLUSTER + encodeRef(it)) },
                onOpenNoPlace = { push(PAGE_NONE) },
                onOpen = onOpen, onBack = ::pop, onOpenRoute = onOpenRoute, focus = focus,
            )
        }
    }
}

/** The map page: top bar with the counts, the canvas, the zoom buttons, the states for nothing to show, the cluster sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapScreen(
    vm: LibraryViewModel,
    data: MapData?,
    mask: LandMask?,
    state: MapViewState,
    selected: ClusterRef?,
    onSelect: (ClusterRef?) -> Unit,
    onOpenCluster: (ClusterRef) -> Unit,
    onOpenNoPlace: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    onOpenRoute: (String) -> Unit,
    focus: MapFocus?,
) {
    val context = LocalContext.current
    val metrics = rememberMapMetrics()
    val controller = rememberMapController(state, metrics, data?.bounds)
    val summary = data?.summary
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()

    // The first fit shows the photos (or the world when there are none); while places are still being read and the person
    // has not touched the map, it follows the photos as they turn up. Opened on a photo's place, the first view is that
    // place instead, and counts as the person's own move so that places read later do not pull the map away from it.
    val bounds = data?.bounds
    LaunchedEffect(state.ready, data != null, bounds) {
        if (!state.ready) return@LaunchedEffect
        if (state.view != null) {
            if (data != null && !state.touched) controller.showAll()
        } else if (focus != null) {
            controller.focusNow(focus)
        } else {
            controller.fitNow()
        }
    }

    // The dot that was tapped: its photos, looked up off the main thread. A lookup belongs to the dot it was made for.
    val lookup by produceState<Lookup?>(null, data, selected) {
        val ref = selected
        if (ref == null || data == null) {
            value = null
            return@produceState
        }
        if (value?.ref != ref) value = null
        value = withContext(Dispatchers.Default) { Lookup(ref, resolve(vm, data, ref)) }
    }
    val sheet = lookup?.takeIf { it.ref == selected }?.found
    LaunchedEffect(sheet) { sheet?.let { controller.centreOn(it.lat, it.lon, SHEET_FOCUS) } }
    // The dot's cell holds no photo any more (moved to Trash, say): close the sheet.
    LaunchedEffect(lookup) { if (lookup != null && lookup?.found == null && lookup?.ref == selected) onSelect(null) }
    // Read only when they change: a drag moves the view every frame and must not recompose this screen.
    val viewReady by remember(state) { derivedStateOf { state.view != null } }
    val zoomInOk by remember(controller) { derivedStateOf { controller.canZoomIn() } }
    val zoomOutOk by remember(controller) { derivedStateOf { controller.canZoomOut() } }

    val canRead = data?.canRead ?: true
    val located = summary?.located ?: 0
    val mapShown = data != null && canRead && located > 0

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            PushedTopBar(
                title = "Map",
                onBack = onBack,
                scroll = scroll,
                subtitle = when {
                    summary == null -> null
                    mapShown -> "${MapText.photos(located)} on the map"
                    else -> null
                },
                below = {
                    val none = summary?.unlocated ?: 0
                    val unread = summary?.unread ?: 0
                    if (summary != null && canRead && (none > 0 || unread > 0)) {
                        Row(Modifier.padding(horizontal = Spacing.m).padding(bottom = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                            if (none > 0) {
                                AssistChip(
                                    onClick = onOpenNoPlace,
                                    label = { Text("${SizeFormat.count(none)} with no location") },
                                    leadingIcon = { Icon(Icons.Outlined.LocationOff, contentDescription = null) },
                                )
                            }
                            if (unread > 0) {
                                AssistChip(
                                    onClick = {},
                                    enabled = false,
                                    label = { Text("Reading places, ${SizeFormat.count(unread)} left") },
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            MapCanvas(
                state = state,
                controller = controller,
                metrics = metrics,
                data = data.takeIf { mapShown },
                mask = mask,
                selected = selected,
                onCluster = onSelect,
                description = when {
                    mapShown -> "Map of the world. ${MapText.photos(located)} have a place.${if (focus != null) " It opened on the place of the photo you came from." else ""} Use the zoom buttons or open a place from the list below."
                    else -> "Map of the world, with no photos on it yet"
                },
                backdrop = !mapShown,
                mark = focus,
            )
            // Nothing to put on the map yet: say why, and what to do, over the dim land.
            AnimatedVisibility(
                visible = !mapShown,
                enter = fadeIn(LocalMotion.current.effects()),
                exit = fadeOut(LocalMotion.current.effectsFast()),
            ) {
                MapEmpty(data = data, onOpenRoute = onOpenRoute)
            }
            AnimatedVisibility(
                visible = mapShown && viewReady,
                modifier = Modifier.align(Alignment.BottomEnd),
                enter = fadeIn(LocalMotion.current.effects()) + scaleIn(LocalMotion.current.spatialFast(), initialScale = BUTTONS_FROM),
                exit = fadeOut(LocalMotion.current.effectsFast()) + scaleOut(LocalMotion.current.spatialFast(), targetScale = BUTTONS_FROM),
            ) {
                MapButtons(controller, zoomInOk, zoomOutOk, Modifier.padding(end = Spacing.m, bottom = barClearance() + Spacing.m))
            }
        }
    }

    if (sheet != null) {
        ClusterSheet(
            info = sheet.info,
            items = sheet.items,
            canZoomIn = zoomInOk && MapController.canSplit(sheet.bounds, metrics.maxScale),
            onOpenAll = { selected?.let(onOpenCluster) },
            onOpenItem = { index -> onOpen(sheet.items, index) },
            onZoomIn = {
                onSelect(null)
                controller.show(sheet.bounds)
            },
            onDismiss = { onSelect(null) },
        )
    }
}

/** Zoom in, zoom out and show every photo: the buttons that stand in for pinching (and for TalkBack and a mouse). */
@Composable
private fun MapButtons(controller: MapController, canZoomIn: Boolean, canZoomOut: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        FilledTonalIconButton(onClick = { controller.zoomBy(MapController.ZOOM_STEP) }, enabled = canZoomIn) {
            Icon(Icons.Outlined.Add, contentDescription = "Zoom in")
        }
        FilledTonalIconButton(onClick = { controller.zoomBy(1.0 / MapController.ZOOM_STEP) }, enabled = canZoomOut) {
            Icon(Icons.Outlined.Remove, contentDescription = "Zoom out")
        }
        FilledTonalIconButton(onClick = controller::showAll) {
            Icon(Icons.Outlined.CenterFocusStrong, contentDescription = "Show all photos")
        }
    }
}

/**
 * The map has nothing to draw. Four reasons, each its own words and way out: still reading the library, no permission
 * to read places, places still being read, or no photo has one.
 */
@Composable
private fun MapEmpty(data: MapData?, onOpenRoute: (String) -> Unit) {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked = true }
    val summary = data?.summary
    // The words sit on a band of the page's own colour, fading out above and below: the dotted land behind them no longer crosses the text (core-26).
    val surface = MaterialTheme.colorScheme.surface
    val scrim = Modifier.background(
        Brush.verticalGradient(
            0f to Color.Transparent,
            SCRIM_FULL_FROM to surface.copy(alpha = SCRIM_ALPHA),
            SCRIM_FULL_TO to surface.copy(alpha = SCRIM_ALPHA),
            1f to Color.Transparent,
        ),
    )
    when {
        data == null -> EmptyState(Icons.Outlined.Map, "Looking for places", scrim, tone = EmptyTone.WORKING)
        !data.canRead -> EmptyState(
            Icons.Outlined.LocationOff,
            "Allow photo locations",
            scrim,
            body = "${AppInfo.NAME} reads the place a camera saved in each photo, on this phone only. Nothing is sent anywhere.",
            actionLabel = if (asked) "Open settings" else "Allow",
            onAction = {
                if (asked) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
                } else {
                    request.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                }
            },
        )
        summary != null && summary.reading -> EmptyState(
            Icons.Outlined.Place,
            "Reading places",
            scrim,
            body = "${SizeFormat.count(summary.unread)} photos left to read. Places appear here as they are found.",
            tone = EmptyTone.WORKING,
        )
        else -> EmptyState(
            Icons.Outlined.LocationOff,
            "No photo has a place",
            scrim,
            body = "Cameras save a place in a photo only when location tags are on. Photos you take with them on appear here.",
            actionLabel = "Privacy settings",
            onAction = { onOpenRoute(PRIVACY_SETTINGS_ROUTE) },
        )
    }
}

/** A page of photos from the map: the photos of one dot, or the ones with no place. A grid like any album's. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MapListScreen(
    title: String,
    subtitle: String?,
    all: List<MediaItem>?,
    emptyBody: String,
    settings: AppSettings,
    actions: MediaActions,
    vm: LibraryViewModel,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
) {
    val libraryState = vm.items.collectAsStateWithLifecycle()
    val library by libraryState
    val byId by vm.itemsById.collectAsStateWithLifecycle()
    // The grid shows what is still in the library: a photo trashed from here leaves the page.
    val items = remember(all, byId) { all?.filter { it.id in byId } }
    val selection = rememberSelectionState()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberTrashUndo(snackbar, actions, libraryState)
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            BarOrSelection(selection, items.orEmpty()) {
                PushedTopBar(title, onBack, scroll, subtitle = subtitle, subtitleFade = rememberSubtitleFade(grid))
            }
        },
    ) { padding ->
        when {
            items == null -> EmptyState(Icons.Outlined.Map, "Looking for photos", Modifier.padding(padding), tone = EmptyTone.WORKING)
            items.isEmpty() -> EmptyState(Icons.Outlined.Place, "Nothing here", Modifier.padding(padding), body = emptyBody, actionLabel = "Back", onAction = onBack)
            else -> MediaGrid(
                items = items,
                settings = settings,
                onOpen = { openInGridOrder(items, it, settings.gridDirection, onOpen) },
                selection = selection,
                state = grid,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = barClearance() + Spacing.m),
                fastScroll = settings.fastScroller,
                direction = settings.gridDirection,
            )
        }
    }
    SelectionActionsHost(selection, items.orEmpty(), settings, actions, snackbar, onTrashed = undo::onTrashed)
}

/** The answer to "what is in this dot": [found] is null when its cell holds no photo now. */
private class Lookup(val ref: ClusterRef, val found: Resolved?, val sorted: List<MediaItem>? = null)

/** A dot opened: where it is, its photos newest first and the box round them. */
private class Resolved(val info: ClusterInfo, val items: List<MediaItem>, val lat: Double, val lon: Double, val bounds: GeoBounds)

/** The photos of the cluster [ref] in [data], or null when its cell holds none now. Call on a background thread. */
private fun resolve(vm: LibraryViewModel, data: MapData, ref: ClusterRef): Resolved? {
    val level = data.clusters.level(ref.z)
    val index = level.indexOfKey(ref.key)
    if (index < 0) return null
    val byId = vm.itemsById.value
    val items = level.members(index).asList().mapNotNull { byId[it] }.sortedByDescending { it.takenMs }
    if (items.isEmpty()) return null
    val lat = level.lat[index].toDouble()
    val lon = level.lon[index].toDouble()
    val dates = MapText.dateRange(items.map { it.takenMs }, ZoneId.systemDefault(), Locale.getDefault())
    return Resolved(ClusterInfo(items.size, MapText.coordinates(lat, lon), dates), items, lat, lon, level.bounds(index))
}

/** The photos and videos the map has no place for (the ones its "no location" count is of), in the person's own sort. Call on a background thread. */
private fun noPlaceItems(data: MapData, settings: AppSettings): List<MediaItem> =
    Sorting.apply(data.unlocated, settings.sortKey, settings.sortDescending)

private fun encodeRef(ref: ClusterRef) = "${ref.z}/${ref.key}"

private fun decodeRef(text: String): ClusterRef? {
    val z = text.substringBefore('/').toIntOrNull() ?: return null
    val key = text.substringAfter('/', "").toLongOrNull() ?: return null
    return ClusterRef(z, key)
}

private const val PAGE_MAP = "map"
private const val PAGE_NONE = "none"
private const val SCRIM_ALPHA = 0.94f
private const val SCRIM_FULL_FROM = 0.28f
private const val SCRIM_FULL_TO = 0.72f
private const val PAGE_CLUSTER = "cluster:"
private const val PUSH_SCALE = 0.96f
private const val POP_SCALE = 0.9f
private const val BUTTONS_FROM = 0.6f
