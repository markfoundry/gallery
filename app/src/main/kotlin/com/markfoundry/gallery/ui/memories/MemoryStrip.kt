package com.markfoundry.gallery.ui.memories

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.domain.MemoryPrefs
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.LocalNavAnimatedVisibilityScope
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The memory strip at the top of Photos (design 5.4 and 5.37): Today, the newest recent trip, the newest "On this
 * day" and recent days, at most eight 118 x 157 dp cards, then a tonal "See all". It shows only when the Look's
 * `showMemoriesStrip` is on and there is at least one memory, so with it off the first header sits right under the
 * title. Tapping a card calls [onOpenMemory] with the memory's id (route `memory/{id}`) and the card flies into the
 * memory's hero; "See all" calls [onSeeAll] (route `memories`). A long press (or TalkBack's action) hides a memory;
 * with [messages] (the shell's snackbar host) it says so with Undo.
 *
 * Its height never animates: it is the grid's top content, and the grid lays out again for every change of it. It
 * fades in instead, the first time it appears.
 */
@Composable
fun MemoryStrip(
    vm: LibraryViewModel,
    onOpenMemory: (id: String) -> Unit,
    onSeeAll: () -> Unit,
    modifier: Modifier = Modifier,
    messages: SnackbarHostState? = null,
) {
    if (!LocalLookTokens.current.showMemoriesStrip) return
    val context = LocalContext.current
    val store = remember(context) { MemoriesHub.prefs(context) }
    val book = rememberMemoryBook(vm)
    if (messages != null) {
        val notice by MemoriesHub.notice.collectAsStateWithLifecycle()
        LaunchedEffect(notice) {
            val n = notice ?: return@LaunchedEffect
            MemoriesHub.consumed(n)
            MemoriesHub.scope.launch { messages.showWithUndo(n.message, n.undo) }
        }
    }
    val strip = book?.strip.orEmpty()
    if (strip.isEmpty()) return

    val state = rememberLazyListState()
    val navScope = LocalNavAnimatedVisibilityScope.current
    val target = MemoriesHub.stripTarget
    val motion = LocalMotion.current
    val alpha = remember { Animatable(if (MemoriesHub.stripShown || motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        MemoriesHub.stripShown = true
        alpha.animateTo(1f, motion.effectsSlow())
    }
    LazyRow(
        state = state,
        modifier = modifier.fillMaxWidth().graphicsLayer { this.alpha = alpha.value },
        contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, top = Spacing.s, bottom = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MemorySizes.gap),
    ) {
        itemsIndexed(strip, key = { _, m -> m.id }) { index, m ->
            MemoryCard(
                memory = m,
                style = CardStyle.STRIP,
                onClick = {
                    MemoriesHub.stripTarget = m.id
                    onOpenMemory(m.id)
                },
                modifier = itemMotion().width(MemorySizes.stripWidth),
                spoken = m.stripSpoken,
                onHide = { hideMemory(store, m, messages) },
                parallax = { state.parallaxOf(index) },
                shared = if (target == m.id && navScope != null) SharedMemory(stripKey(m.id), navScope) else null,
            )
        }
        item(key = SEE_ALL) { SeeAllCard(onSeeAll, itemMotion()) }
    }
}

private const val SEE_ALL = "see-all"

/** The shared-bounds key between a strip card and the hero of `memory/{id}`. */
internal fun stripKey(id: String) = "memory-strip-$id"

/** Hides [m] and, with a snackbar host, offers Undo for 6 s (design 5.46 snackbar rules). */
internal fun hideMemory(store: JsonFileState<MemoryPrefs>, m: Memory, messages: SnackbarHostState?) {
    store.update { it.hide(m.id) }
    if (messages != null) MemoriesHub.scope.launch { messages.showWithUndo(HIDDEN_MESSAGE) { store.update { it.unhide(m.id) } } }
}

internal const val HIDDEN_MESSAGE = "Memory hidden"

/** One line, 6 s with an action and 4 s without (design 5.46). */
internal suspend fun SnackbarHostState.showWithUndo(message: String, undo: (() -> Unit)?) {
    val ms = if (undo != null) UNDO_MS else PLAIN_MS
    val result = withTimeoutOrNull(ms) {
        showSnackbar(message, actionLabel = if (undo != null) "Undo" else null, duration = SnackbarDuration.Indefinite)
    }
    if (result == SnackbarResult.ActionPerformed) undo?.invoke()
}

private const val UNDO_MS = 6_000L
private const val PLAIN_MS = 4_000L

/** Where item [index] sits in the row, -1 (start edge) to 1 (end edge); 0 when it is not laid out. Read while drawing. */
internal fun LazyListState.parallaxOf(index: Int): Float {
    val info = layoutInfo
    val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return 0f
    return parallaxFraction(item.offset, item.size, info.viewportStartOffset, info.viewportEndOffset)
}

/** The centre of an item [offset]..[offset]+[size] against the centre of the viewport, as -1 to 1. */
internal fun parallaxFraction(offset: Int, size: Int, viewportStart: Int, viewportEnd: Int): Float {
    val half = (viewportEnd - viewportStart) / 2f
    if (half <= 0f) return 0f
    val center = offset + size / 2f
    return ((center - (viewportStart + half)) / half).coerceIn(-1f, 1f)
}
