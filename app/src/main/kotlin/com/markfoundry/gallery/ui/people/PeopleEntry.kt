package com.markfoundry.gallery.ui.people

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.ModelStatus
import com.markfoundry.gallery.settings.AppSettings

/**
 * People, start to finish, behind one composable: consent, the grid, a person, review, settings and
 * hidden people, with their own back stack. Not wired into AppRoot yet; to wire it, add one route:
 *
 * ```
 * composable("people") { PeopleEntry(vm, settings, ::open, onBack = { nav.popBackStack() }) }
 * ```
 *
 * [onOpen] is AppRoot's viewer opener; People never navigates to the viewer itself.
 */
@Composable
fun PeopleEntry(
    library: LibraryViewModel,
    settings: AppSettings,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller: PeopleController = viewModel()
    val items by library.items.collectAsStateWithLifecycle()
    val trashed by library.trashed.collectAsStateWithLifecycle()
    val access by library.access.collectAsStateWithLifecycle()
    LaunchedEffect(items, trashed, access) { controller.setLibrary(items?.let { LibraryInput(it, trashed, access) }) }
    val state by controller.state.collectAsStateWithLifecycle()
    val notice by controller.notice.collectAsStateWithLifecycle()
    var stack by rememberSaveable { mutableStateOf(listOf(GRID)) }
    var askTurnOff by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    fun push(route: String) {
        stack = stack + route
    }

    fun pop() {
        if (stack.size > 1) stack = stack.dropLast(1) else onBack()
    }

    LaunchedEffect(notice) {
        val n = notice ?: return@LaunchedEffect
        val r = snackbar.showSnackbar(n.message, actionLabel = if (n.undo != null) "Undo" else null, duration = SnackbarDuration.Short)
        if (r == SnackbarResult.ActionPerformed) controller.undo(n) else controller.clearNotice(n)
    }
    BackHandler(enabled = stack.size > 1) { pop() }

    val route = stack.last()
    val library2 = items.orEmpty()
    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when {
                route == SETTINGS -> PeopleSettingsScreen(controller, state, onBack = ::pop, onHidden = { push(HIDDEN) }, onTurnedOff = { stack = listOf(GRID) })
                !state.prefs.enabled -> ConsentScreen(onTurnOn = controller::turnOn, onNotNow = {
                    controller.notNow()
                    onBack()
                })
                state.models == null -> Unit
                state.models == ModelStatus.MISSING -> ModelsMissing(onTurnOff = { askTurnOff = true })
                state.modelFailed -> PeopleNotWorking(onTryAgain = controller::scanNow, onTurnOff = { askTurnOff = true })
                route == HIDDEN -> HiddenPeopleScreen(controller, state, onBack = ::pop)
                route.startsWith(PERSON) -> {
                    val (id, focus) = route.removePrefix(PERSON).split(':').let { it[0].toLong() to (it.getOrNull(1) == "1") }
                    PersonScreen(controller, id, focus, settings, library2, onOpen, onReview = { push("$REVIEW$id") }, onBack = ::pop)
                }
                route.startsWith(REVIEW) -> ReviewScreen(controller, route.removePrefix(REVIEW).toLong(), library2, onOpen, onDone = ::pop)
                else -> PeopleGridScreen(
                    controller, state, onBack = onBack,
                    onPerson = { id, focus -> push("$PERSON$id:${if (focus) 1 else 0}") },
                    onHidden = { push(HIDDEN) },
                    onSettings = { push(SETTINGS) },
                )
            }
        }
    }

    if (askTurnOff) {
        AlertDialog(
            onDismissRequest = { askTurnOff = false },
            title = { Text("Delete all face data?") },
            text = { Text("All groups, names and face data are removed from this phone. Your photos are not touched. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    askTurnOff = false
                    FaceCrops.clear()
                    controller.deleteAll { stack = listOf(GRID) }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { askTurnOff = false }) { Text("Cancel") } },
        )
    }
}

private const val GRID = "grid"
private const val SETTINGS = "settings"
private const val HIDDEN = "hidden"
private const val PERSON = "person:"
private const val REVIEW = "review:"
