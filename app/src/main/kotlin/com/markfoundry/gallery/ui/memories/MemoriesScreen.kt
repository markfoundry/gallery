package com.markfoundry.gallery.ui.memories

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import com.markfoundry.gallery.domain.Memory
import com.markfoundry.gallery.domain.MemoryBook
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass

private enum class ListState { LOADING, EMPTY, CONTENT }

/**
 * Memories (design 5.37): "On this day" (two columns of 4:5 cards), "Recent days" (a row of the strip's 3:4 cards)
 * and "Trips" (full-width 16:9 cards; the section is absent without located photos). Placeholders in the final
 * layout while the first build runs, then a cross-fade; the designed empty state for a new library. A long press (or
 * TalkBack's action) hides a memory; hidden ones are restored from the overflow's "Hidden memories".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoriesScreen(
    book: MemoryBook?,
    grid: LazyGridState,
    onBack: () -> Unit,
    onOpen: (Memory) -> Unit,
    onHide: (Memory) -> Unit,
    onShowHidden: () -> Unit,
    scope: AnimatedVisibilityScope?,
) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val motion = LocalMotion.current
    val state = when {
        book == null -> ListState.LOADING
        book.isEmpty -> ListState.EMPTY
        else -> ListState.CONTENT
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            PushedTopBar(
                title = "Memories",
                onBack = onBack,
                scroll = scroll,
                actions = {
                    val hidden = book?.hidden.orEmpty()
                    if (hidden.isNotEmpty()) HiddenMenu(hidden.size, onShowHidden)
                },
            )
        },
    ) { pad ->
        val columns = if (LocalWidthClass.current == WidthClass.COMPACT) 2 else 4
        val padding = PaddingValues(
            start = Spacing.screenMargin,
            end = Spacing.screenMargin,
            top = pad.calculateTopPadding(),
            bottom = barClearance() + Spacing.m,
        )
        AnimatedContent(state, transitionSpec = { motion.fadeThrough() }, label = "memories") { s ->
            when (s) {
                ListState.LOADING -> Placeholders(columns, padding)
                ListState.EMPTY -> EmptyState(
                    Icons.Outlined.AutoAwesome,
                    "No memories yet",
                    Modifier.padding(pad).appear(),
                    body = "Days, trips and anniversaries will collect here as your library grows.",
                )
                ListState.CONTENT -> LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = grid,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = padding,
                    horizontalArrangement = Arrangement.spacedBy(MemorySizes.gap),
                    verticalArrangement = Arrangement.spacedBy(MemorySizes.gap),
                ) {
                    val b = book ?: MemoryBook.EMPTY
                    val target = MemoriesHub.listTarget
                    fun shared(m: Memory) = if (target == m.id && scope != null) SharedMemory(listKey(m.id), scope) else null
                    fun open(m: Memory) {
                        MemoriesHub.listTarget = m.id
                        onOpen(m)
                    }
                    if (b.onThisDay.isNotEmpty()) {
                        heading("h-otd", "On this day")
                        items(b.onThisDay, key = { it.id }) { m ->
                            MemoryCard(m, CardStyle.GRID, onClick = { open(m) }, modifier = itemMotion(), onHide = { onHide(m) }, shared = shared(m))
                        }
                    }
                    if (b.recentDays.isNotEmpty()) {
                        heading("h-recent", "Recent days")
                        item(key = "recent", span = { GridItemSpan(maxLineSpan) }, contentType = "recent") {
                            RecentRow(b.recentDays, itemMotion(), onOpen = ::open, onHide = onHide, shared = ::shared)
                        }
                    }
                    if (b.trips.isNotEmpty()) {
                        heading("h-trips", "Trips")
                        val span = if (columns == 2) 2 else columns / 2
                        items(b.trips, key = { it.id }, span = { GridItemSpan(span) }) { m ->
                            MemoryCard(m, CardStyle.WIDE, onClick = { open(m) }, modifier = itemMotion(), onHide = { onHide(m) }, shared = shared(m))
                        }
                    }
                }
            }
        }
    }
}

/** The shared-bounds key between a Memories screen card and its hero. */
internal fun listKey(id: String) = "memory-list-$id"

private fun LazyGridScope.heading(key: String, text: String) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = "heading") { SectionTitle(text, itemMotion()) }
}

/** Recent days as a row of strip-sized cards that runs to the screen edges. */
@Composable
private fun RecentRow(
    days: List<Memory>,
    modifier: Modifier,
    onOpen: (Memory) -> Unit,
    onHide: (Memory) -> Unit,
    shared: (Memory) -> SharedMemory?,
) {
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        modifier = modifier.fillMaxWidth().bleed(Spacing.screenMargin),
        contentPadding = PaddingValues(horizontal = Spacing.screenMargin),
        horizontalArrangement = Arrangement.spacedBy(MemorySizes.gap),
    ) {
        items(days, key = { it.id }) { m ->
            MemoryCard(
                m,
                CardStyle.STRIP,
                onClick = { onOpen(m) },
                modifier = itemMotion().width(MemorySizes.stripWidth),
                onHide = { onHide(m) },
                shared = shared(m),
            )
        }
    }
}

/** Lets a row inside the padded grid reach both screen edges. */
private fun Modifier.bleed(margin: Dp): Modifier = layout { measurable, constraints ->
    val extra = margin.roundToPx() * 2
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

@Composable
private fun HiddenMenu(count: Int, onShowHidden: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Hidden memories ($count)") },
                leadingIcon = { Icon(Icons.Outlined.Visibility, contentDescription = null) },
                onClick = {
                    open = false
                    onShowHidden()
                },
            )
        }
    }
}

/** The screen's final layout in `surfaceContainer`: two anniversary cards, a row of days, a trip. */
@Composable
private fun Placeholders(columns: Int, padding: PaddingValues) {
    Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.spacedBy(MemorySizes.gap)) {
        TitlePlaceholder()
        Row(horizontalArrangement = Arrangement.spacedBy(MemorySizes.gap)) {
            repeat(columns) { CardPlaceholder(CardStyle.GRID, Modifier.weight(1f)) }
        }
        TitlePlaceholder()
        Row(horizontalArrangement = Arrangement.spacedBy(MemorySizes.gap)) {
            repeat(3) { CardPlaceholder(CardStyle.STRIP, Modifier.width(MemorySizes.stripWidth)) }
        }
        TitlePlaceholder()
        CardPlaceholder(CardStyle.WIDE, Modifier.fillMaxWidth())
    }
}
