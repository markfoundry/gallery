package com.markfoundry.gallery.ui.memories

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.actions.rememberMediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.domain.MemoryBook
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.components.LocalNavAnimatedVisibilityScope
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.MotionTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Memories, start to finish, behind one composable (design 5.37): the Memories screen, a memory's detail and hidden
 * memories, with their own back stack (saved across rotation; system back pops it, then calls [onBack]). Route
 * `memories` opens the list; route `memory/{id}` passes [startId] and opens that memory, so back leaves at once.
 * [startHidden] opens the hidden memories page instead (for Settings > Grid > "Hidden memories", design 5.37).
 * [onOpen] is the shell's viewer opener; Memories never navigates to the viewer itself. [actions] is the shell's
 * `MediaActions` (one is made here when it is not given).
 */
@Composable
fun MemoriesEntry(
    vm: LibraryViewModel,
    settings: AppSettings,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    startId: String? = null,
    actions: MediaActions? = null,
    startHidden: Boolean = false,
) {
    val media = actions ?: rememberMediaActions(onChanged = vm::refresh)
    val context = LocalContext.current
    val store = remember(context) { MemoriesHub.prefs(context) }
    val book = rememberMemoryBook(vm)
    // Snapshot state, not `vm.items.value`: the Trash snackbar waits on snapshotFlow, which a plain StateFlow read never wakes.
    val library by vm.items.collectAsStateWithLifecycle()
    var stack by rememberSaveable(startId, startHidden) {
        mutableStateOf(
            when {
                startId != null -> listOf(DETAIL + startId)
                startHidden -> listOf(HIDDEN)
                else -> listOf(LIST)
            },
        )
    }
    var forward by remember { mutableStateOf(true) }
    val snackbar = remember { SnackbarHostState() }
    val listGrid = rememberLazyGridState()
    val navScope = LocalNavAnimatedVisibilityScope.current
    val motion = LocalMotion.current

    fun push(route: String) {
        forward = true
        stack = stack + route
    }

    fun pop() {
        if (stack.size > 1) {
            forward = false
            stack = stack.dropLast(1)
        } else {
            onBack()
        }
    }

    fun message(text: String, undo: (() -> Unit)? = null) {
        MemoriesHub.scope.launch { snackbar.showWithUndo(text, undo) }
    }

    BackHandler(enabled = stack.size > 1) { pop() }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        AnimatedContent(stack.last(), modifier = Modifier.padding(padding), transitionSpec = { stackTransition(forward, motion) }, label = "memoriesStack") { route ->
            Box(Modifier.fillMaxSize()) {
                when {
                    route == LIST -> MemoriesScreen(
                        book = book,
                        grid = listGrid,
                        onBack = ::pop,
                        onOpen = { push(DETAIL + it.id) },
                        onHide = { m ->
                            store.update { it.hide(m.id) }
                            message(HIDDEN_MESSAGE) { store.update { it.unhide(m.id) } }
                        },
                        onShowHidden = { push(HIDDEN) },
                        scope = this@AnimatedContent,
                    )
                    route == HIDDEN -> HiddenMemoriesScreen(
                        hidden = book?.hidden.orEmpty(),
                        onShow = { m ->
                            store.update { it.unhide(m.id) }
                            message("Memory shown again")
                        },
                        onBack = ::pop,
                    )
                    route.startsWith(DETAIL) -> {
                        val id = route.removePrefix(DETAIL)
                        // Opened from the Photos strip (the route's own memory): the hero pairs with the strip card.
                        val fromStrip = stack.size == 1 && id == startId
                        val (memory, resolving) = rememberMemory(book, id)
                        MemoryDetailScreen(
                            memory = memory,
                            resolving = resolving,
                            settings = settings,
                            actions = media,
                            library = { library },
                            snackbar = snackbar,
                            onOpen = onOpen,
                            onBack = ::pop,
                            onHide = { m ->
                                store.update { it.hide(m.id) }
                                val undo = { store.update { it.unhide(m.id) } }
                                if (fromStrip) {
                                    // This screen closes now: the strip's snackbar says it.
                                    MemoriesHub.post(MemoryNotice(HIDDEN_MESSAGE, undo))
                                    onBack()
                                } else {
                                    pop()
                                    message(HIDDEN_MESSAGE, undo)
                                }
                            },
                            onSetCover = { m, item ->
                                store.update { it.withCover(m.id, item.id) }
                                message("Cover changed")
                            },
                            shared = when {
                                fromStrip -> navScope?.let { SharedMemory(stripKey(id), it) }
                                else -> SharedMemory(listKey(id), this@AnimatedContent)
                            },
                        )
                    }
                }
            }
        }
    }
}

private const val LIST = "list"
private const val HIDDEN = "hidden"
private const val DETAIL = "memory:"

/** Pushing grows the new screen in from 0.96; going back shrinks the leaving one towards 0.9 (design 4.4). */
private fun AnimatedContentTransitionScope<String>.stackTransition(forward: Boolean, m: MotionTokens): ContentTransform = when {
    m.reduced -> fadeIn(m.effects()) togetherWith fadeOut(m.effects())
    forward -> (fadeIn(m.effects()) + scaleIn(m.spatial(), initialScale = PUSH_SCALE)) togetherWith fadeOut(m.effectsFast())
    else -> fadeIn(m.effects()) togetherWith (fadeOut(m.effects()) + scaleOut(m.spatial(), targetScale = POP_SCALE))
}

private const val PUSH_SCALE = 0.96f
private const val POP_SCALE = 0.9f

/**
 * The memory [id] from the book, or rebuilt from the library when the book no longer lists it (a day that is no
 * longer recent). Second: true while that is still being worked out.
 */
@Composable
private fun rememberMemory(book: MemoryBook?, id: String): Pair<Memory?, Boolean> {
    val found = book?.find(id)
    val resolved by produceState<Pair<Memory?, Boolean>>(null to true, book, id, found == null) {
        value = when {
            book == null -> null to true
            found != null -> found to false
            else -> withContext(Dispatchers.Default) { MemoriesHub.resolve(id) } to false
        }
    }
    return if (found != null) found to false else resolved
}
