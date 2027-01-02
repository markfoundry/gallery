package com.markfoundry.gallery.ui.cloudlib

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.markfoundry.gallery.backup.BackupScheduler
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.removal.CloudDeletes
import com.markfoundry.gallery.backup.cloud.removal.PhoneCloudDeletes
import com.markfoundry.gallery.backup.cloud.restore.PhoneRestoreQueue
import com.markfoundry.gallery.cloudgrid.CloudHiddenStore
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.Route
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.popFrom
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import com.markfoundry.sealedbucket.backup.cloud.engine.KeyPresence
import com.markfoundry.sealedbucket.backup.cloud.engine.keyPresence
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryVisit
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/**
 * One visit of the Cloud library (routes `cloud-library` and `cloud-viewer`): the real library and the restore queue, kept by the library's back
 * stack entry so the viewer pushed over it shares them, and ended with that entry. Only object ids pass between the two screens. The ids the viewer
 * pages over are held here and not in saved state (a list of thousands is too big for it): after the process ended the viewer comes back on its
 * one saved id ([CloudViewerStart]).
 */
class CloudVisitModel(app: Application) : AndroidViewModel(app) {
    val library = CloudLibraryWiring.visit(app)
    // The sheet counts from the rows of this visit (sizes, kinds, on this phone); the entry only for an id they do not name.
    val restore: RestoreQueue = PhoneRestoreQueue(app, library::details) { CloudViewerModel.rowsOf(library.state.value) }

    /** Delete from cloud over this visit's list: requests are saved on this phone, the worker applies them. */
    val deletes: CloudDeletes = PhoneCloudDeletes(app, library)

    /** The ids the viewer pages over, in the order the list showed them; null after the process ended. Main thread. */
    var viewerIds: List<String>? = null

    /** The tiles and the chip the library showed last, so it comes back from the viewer as it was left. */
    val lastTiles = LastTiles()

    /** The loader of the library's tiles, with the pictures it holds: the screen is made again after the viewer, this is not. */
    val tileLoader = KeptLoader<Any, ImageLoader> { it.shutdown() }

    override fun onCleared() {
        tileLoader.end()
        library.end()
    }
}

/** How a visit is made: the phone's own. A debug harness puts its own here (a repository over its own bucket), as `RestoreWiring.open` takes one for the restore. */
object CloudLibraryWiring {
    @Volatile var visit: (Context) -> LibraryVisit = { phoneLibraryVisit(it) }
}

/** Whether the Cloud library is there at all: a bucket is the backup's destination and its key is on this phone. */
object CloudLibraryGate {
    fun shown(isCloud: Boolean, hasKey: Boolean): Boolean = isCloud && hasKey

    /** [shown] for the files as they are now, read off the main thread. */
    suspend fun shownNow(context: Context): Boolean = withContext(Dispatchers.IO) {
        // The key is asked for only with a cloud set up: a phone without one never loads the library for it.
        val isCloud = BackupStores.config(context).flow.value.isCloud
        shown(isCloud, hasKey = isCloud && CloudSession.phoneRepository(context).keyPresence() != KeyPresence.NONE)
    }
}

/** Where the viewer opens: on [saved] in [ids] while the list it came from is known, else on [saved] alone (after the process ended); null for no id. */
object CloudViewerStart {
    fun of(ids: List<String>?, saved: String?): Pair<List<String>, Int>? {
        if (saved == null) return null
        val at = ids?.indexOf(saved) ?: -1
        return if (ids != null && at >= 0) ids to at else listOf(saved) to 0
    }
}

/** The keys of the two routes' own saved state: the viewer's object id, and the chip the library opens on (used once). */
const val CLOUD_VIEWER_ID = "cloudViewerId"
const val CLOUD_START_FILTER = "cloudStartFilter"

/** The library's route. A route asked for with no bucket set up (from outside, or left behind) shows nothing and goes back. */
@Composable
fun CloudLibraryEntry(entry: NavBackStackEntry, nav: NavController, settings: AppSettings) {
    val context = LocalContext.current
    // Kept with the entry: coming back from the viewer draws the list at once, not a blank frame while the files are read again.
    var shown by rememberSaveable { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(Unit) { if (shown == null) shown = CloudLibraryGate.shownNow(context) }
    when (shown) {
        null -> Unit
        false -> LaunchedEffect(Unit) { nav.popFrom(entry) }
        true -> {
            val visit: CloudVisitModel = viewModel(entry)
            CountedScreen(visit.library)
            val host by produceState<String?>(null) { value = withContext(Dispatchers.IO) { CloudStores.config(context).flow.value.host } }
            val screenNav = remember(visit, nav, context) {
                CloudLibraryNav(
                    openBackup = { backToBackup(nav) },
                    openViewer = { ids, index ->
                        visit.viewerIds = ids
                        nav.navigate(Route.CLOUD_VIEWER) { launchSingleTop = true }
                        ids.getOrNull(index)?.let { nav.currentBackStackEntry?.savedStateHandle?.set(CLOUD_VIEWER_ID, it) }
                    },
                    stopBackup = { BackupScheduler.stopOffMain(context) },
                    openVault = { nav.navigate(Route.VAULT) { launchSingleTop = true } },
                )
            }
            val start = entry.savedStateHandle.get<String>(CLOUD_START_FILTER)?.let { name -> LibraryFilter.entries.firstOrNull { it.name == name } }
            val sharing = remember(visit, context) { phoneShareParts(context, visit.library) }
            val scope = rememberCoroutineScope()
            val hidden = remember(context) {
                val store = CloudHiddenStore.of(context)
                HiddenFromPhotos(store.flow.map { it.ids }.stateIn(scope, SharingStarted.Eagerly, store.flow.value.ids)) { ids -> store.update { it.without(ids) } }
            }
            CloudLibraryScreen(
                visit.library, visit.restore, screenNav,
                onBack = { nav.popFrom(entry) },
                settings = settings,
                host = host,
                startFilter = start,
                onStartFilterUsed = { entry.savedStateHandle.remove<String>(CLOUD_START_FILTER) },
                meteredAllowed = visit.library.meteredAllowed,
                lastTiles = visit.lastTiles,
                tileLoader = visit.tileLoader,
                sharing = sharing,
                hidden = hidden,
                deletes = visit.deletes,
            )
        }
    }
}

/**
 * Opens the Cloud viewer at [route] over a visit kept by the back stack entry of [parentRoute] (Photos, for a moved photo's tile): the same viewer
 * and the same rules as from the library, paging over [ids]. It opens no viewer when [parentRoute] is not on the stack.
 */
fun openCloudViewer(nav: NavController, parentRoute: String, route: String, ids: List<String>, index: Int) {
    val parent = runCatching { nav.getBackStackEntry(parentRoute) }.getOrNull() ?: return
    val id = ids.getOrNull(index) ?: return
    androidx.lifecycle.ViewModelProvider(parent)[CloudVisitModel::class.java].viewerIds = ids
    nav.navigate(route) { launchSingleTop = true }
    nav.currentBackStackEntry?.savedStateHandle?.set(CLOUD_VIEWER_ID, id)
}

/**
 * The viewer's route, over the visit of the entry under it ([parentRoute]: the library, or Photos for a moved photo's tile); without that entry
 * (nothing pushed it) it goes back.
 */
@Composable
fun CloudViewerEntry(
    entry: NavBackStackEntry,
    nav: NavController,
    settings: AppSettings,
    parentRoute: String = Route.CLOUD_LIBRARY,
    first: (id: String) -> List<ToolbarAction> = { emptyList() },
    lostToo: (id: String) -> Boolean = { false },
    infoNote: (id: String) -> String? = { null },
    // Photos: the ids this phone moved to the bucket. With it the bucket's list is read once for this viewer, since the list saved on the
    // phone is only as new as the last visit of the Cloud library and may not name them.
    expected: ((id: String) -> Boolean)? = null,
    // When each of them was moved: a list read before that says nothing of it.
    since: (id: String) -> Long = { 0 },
) {
    val context = LocalContext.current
    val parent = remember(entry) { runCatching { nav.getBackStackEntry(parentRoute) }.getOrNull() }
    if (parent == null) {
        LaunchedEffect(Unit) { nav.popFrom(entry) }
        return
    }
    val visit: CloudVisitModel = viewModel(parent)
    val start = remember(visit) { CloudViewerStart.of(visit.viewerIds, entry.savedStateHandle.get<String>(CLOUD_VIEWER_ID)) }
    if (start == null) {
        LaunchedEffect(Unit) { nav.popFrom(entry) }
        return
    }
    // The list the viewer was opened with lives in this process only: without it the viewer came back after the process ended, on the page it had
    // been swiped to, so no page of it was opened by a tap (docs/PRIVATE-BLUR.md).
    val restored = remember(visit) { visit.viewerIds == null }
    CountedScreen(visit.library)
    // Opened from Photos: the bucket's list is asked for at each start of the viewer (after the screen was counted, so a session can open).
    val recheck = { CloudViewerModel.readList(visit.library, visit.viewModelScope) }
    if (expected != null) LifecycleStartEffect(visit) {
        recheck()
        onStopOrDispose { }
    }
    val sharing = remember(visit, context) { phoneShareParts(context, visit.library) }
    CloudViewerScreen(
        visit.library, visit.restore, start.first, start.second,
        nav = remember(nav, context) {
            CloudViewerNav(
                openBackup = { backToBackup(nav) },
                stopBackup = { BackupScheduler.stopOffMain(context) },
                openVault = { nav.navigate(Route.VAULT) { launchSingleTop = true } },
            )
        },
        onBack = { nav.popFrom(entry) },
        blurInViewer = settings.blurInViewer,
        restored = restored,
        doubleTapPercent = settings.doubleTapZoomPercent,
        onShown = { entry.savedStateHandle[CLOUD_VIEWER_ID] = it },
        sharing = sharing,
        first = first,
        lostToo = lostToo,
        infoNote = infoNote,
        expected = expected ?: { false },
        since = since,
        recheck = recheck,
        stripLocationOnShare = settings.stripLocationOnShare,
        previewStrip = settings.previewStrip,
        // The library's viewer only: the card of what waits, Cancel and Put back are the library's, not the Photos screen's.
        deletes = visit.deletes.takeIf { parentRoute == Route.CLOUD_LIBRARY },
    )
}

/** A screen of the visit is on while it is started: the visit's session closes when none is ([LibraryVisit.screenStopped]). */
@Composable
private fun CountedScreen(library: LibraryVisit) {
    LifecycleStartEffect(library) {
        library.screenStarted()
        onStopOrDispose { library.screenStopped() }
    }
}

/** Back to the Back up page the library was opened from, or to a new one (the library came from a notification). */
private fun backToBackup(nav: NavController) {
    if (!nav.popBackStack(Route.BACKUP, inclusive = false)) nav.navigate(Route.BACKUP) { launchSingleTop = true }
}
