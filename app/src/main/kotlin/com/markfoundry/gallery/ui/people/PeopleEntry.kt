package com.markfoundry.gallery.ui.people

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.theme.LocalMotion

/** What a People page shows instead of its route while People cannot show it yet. */
private enum class Gate { ROUTE, CONSENT, LOADING, MISSING, FAILED }

@Immutable
private data class Shown(val depth: Int, val route: String, val gate: Gate) {
    val key: String get() = if (gate == Gate.ROUTE) "route:$route" else "gate:$gate"
}

/**
 * People, start to finish, behind one composable (design 5.23 to 5.27): consent, the grid, a person, review,
 * settings and hidden people, with its own back stack that survives rotation. Pages push and pop with the shell's
 * motion, and a person's face flies from their grid cell to their page. While People is off the consent screen
 * shows; with the face models missing (this build) an honest "not installed" page does, and nothing is scanned.
 *
 * Routed by the shell at `people` and `people/consent`. [initialPersonId] (and [openReview]) start on a person, for
 * `person/{id}` and `person/{id}/review` (Search opens people that way). [onOpen] is the shell's viewer opener. [sayOutside]
 * shows a message on the shell's host, for a page that closes People itself (its own host goes with it).
 */
@Composable
fun PeopleEntry(
    library: LibraryViewModel,
    settings: AppSettings,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    initialPersonId: Long? = null,
    openReview: Boolean = false,
    sayOutside: (String) -> Unit = {},
) {
    val controller: PeopleController = viewModel()
    // index3: People forgets faces of photos that are gone, so it waits for a read checked against MediaStore.
    // The list and the volumes it was read with come as one value (review 1225b, P1 1).
    val confirmed by library.confirmedLibrary.collectAsStateWithLifecycle()
    val trashed by library.trashed.collectAsStateWithLifecycle()
    val access by library.access.collectAsStateWithLifecycle()
    // statsblur: where each photo is now, for the face crops of photos that moved into or out of a blurred folder.
    val photosById by library.itemsById.collectAsStateWithLifecycle()
    LaunchedEffect(confirmed, trashed, access) { controller.setLibrary(confirmed?.let { LibraryInput(it.items, trashed, access, it.volumes) }) }
    val state by controller.state.collectAsStateWithLifecycle()
    val notice by controller.notice.collectAsStateWithLifecycle()
    var stack by rememberSaveable { mutableStateOf(PeopleStack.initial(initialPersonId, openReview)) }
    var askDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val gridState = rememberLazyGridState()
    val seen = remember { HashSet<Long>() }
    val actions = rememberMediaActions(onChanged = library::refresh)
    val motion = LocalMotion.current
    val photos = confirmed?.items.orEmpty()

    fun push(route: String) {
        stack = stack + route
    }

    fun pop() {
        val next = PeopleStack.pop(stack)
        if (next != null) stack = next else onBack()
    }

    /** The page's person is gone: say so where Back lands, on People's host or, when this closes People, on the shell's. */
    fun gone(message: String) {
        if (PeopleStack.pop(stack) != null) controller.notify(message) else sayOutside(message)
        pop()
    }

    /** "Turn off People" outside Settings: with no face data there is nothing to confirm (design 5.27). */
    fun turnOff() {
        if (turnOffNeedsConfirm(state.storageBytes)) {
            askDelete = true
        } else {
            controller.deleteAll("People turned off") { stack = listOf(PeopleStack.GRID) }
        }
    }

    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(n.message, actionLabel = if (n.canUndo) "Undo" else null, duration = SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) controller.undo(n) else controller.clearNotice(n)
    }
    BackHandler(enabled = stack.size > 1) { pop() }

    val route = stack.last()
    val gate = when {
        !PeopleStack.needsModels(route) -> Gate.ROUTE
        !state.prefs.enabled -> Gate.CONSENT
        state.loadFailed -> Gate.FAILED
        state.models == null -> Gate.LOADING
        state.models == ModelStatus.MISSING -> Gate.MISSING
        state.modelFailed -> Gate.FAILED
        else -> Gate.ROUTE
    }
    val shown = Shown(stack.size, route, gate)

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        SharedTransitionLayout(Modifier.fillMaxSize().padding(pad)) {
            CompositionLocalProvider(LocalPeopleShared provides this, LocalFacePhotos provides photosById) {
                AnimatedContent(
                    targetState = shown,
                    contentKey = { it.key },
                    transitionSpec = {
                        when {
                            targetState.depth > initialState.depth -> motion.peoplePage(forward = true)
                            targetState.depth < initialState.depth -> motion.peoplePage(forward = false)
                            else -> motion.fadeThrough()
                        }
                    },
                    label = "peoplePages",
                ) { page ->
                    CompositionLocalProvider(LocalPeopleVisibility provides this) {
                        when (page.gate) {
                            Gate.CONSENT -> ConsentScreen(
                                onTurnOn = controller::turnOn,
                                onNotNow = {
                                    controller.notNow()
                                    onBack()
                                },
                            )
                            Gate.LOADING -> PeopleLoadingScreen(onBack = ::pop)
                            Gate.MISSING -> ModelsMissingScreen(onBack = ::pop, onSettings = { push(PeopleStack.SETTINGS) }, onTurnOff = ::turnOff)
                            Gate.FAILED -> PeopleNotWorkingScreen(
                                onBack = ::pop,
                                onSettings = { push(PeopleStack.SETTINGS) },
                                onTryAgain = controller::tryAgain,
                                onTurnOff = ::turnOff,
                            )
                            Gate.ROUTE -> when (val screen = PeopleStack.parse(page.route)) {
                                PeopleStack.Screen.Grid -> PeopleGridScreen(
                                    controller, state, gridState, seen,
                                    onBack = ::pop,
                                    onPerson = { id, focus -> push(PeopleStack.person(id, focus)) },
                                    onHidden = { push(PeopleStack.HIDDEN) },
                                    onSettings = { push(PeopleStack.SETTINGS) },
                                )
                                PeopleStack.Screen.Settings -> PeopleSettingsScreen(
                                    controller, state,
                                    onBack = ::pop,
                                    onHidden = { push(PeopleStack.HIDDEN) },
                                    // The consent screen is the only way in: back to the start, which shows it.
                                    onTurnOn = { stack = listOf(PeopleStack.GRID) },
                                    onAskDelete = { askDelete = true },
                                    deleting = deleting,
                                )
                                PeopleStack.Screen.Hidden -> HiddenPeopleScreen(controller, state, onBack = ::pop)
                                is PeopleStack.Screen.Person -> PersonScreen(
                                    controller, screen.id, screen.focusName, settings, photos, actions, onOpen,
                                    onReview = { push(PeopleStack.review(screen.id)) },
                                    onBack = ::pop,
                                    onGone = ::gone,
                                )
                                is PeopleStack.Screen.Review -> ReviewScreen(controller, screen.personId, photos, onOpen, onDone = ::pop)
                            }
                        }
                    }
                }
            }
        }
    }

    if (askDelete) {
        DeleteAllDialog(
            onDismiss = { askDelete = false },
            onDelete = {
                askDelete = false
                deleting = true
                FaceCrops.clear()
                // From Settings the page stays and shows "People is off"; elsewhere People starts over at consent.
                val fromSettings = stack.last() == PeopleStack.SETTINGS
                controller.deleteAll {
                    deleting = false
                    if (!fromSettings) stack = listOf(PeopleStack.GRID)
                }
            },
        )
    }
}
