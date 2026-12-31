package com.markfoundry.gallery.ui.tags

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CallMerge
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.LibraryViewModel
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.OrganizeStores
import com.markfoundry.gallery.data.TagStore
import com.markfoundry.gallery.domain.Albums
import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagNames
import com.markfoundry.gallery.domain.TagSummary
import com.markfoundry.gallery.domain.TagUndo
import com.markfoundry.gallery.domain.Sorting
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.ui.albums.CoverThumb
import com.markfoundry.gallery.ui.albums.ListThumbShape
import com.markfoundry.gallery.ui.albums.NameDialog
import com.markfoundry.gallery.ui.albums.OrganizeSizes
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.components.dot.LinearProgressIndicator
import com.markfoundry.gallery.ui.albums.SelectionActionsHost
import com.markfoundry.gallery.ui.albums.ThumbRow
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.fadeInOnChange
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.albums.rememberSubtitleFade
import com.markfoundry.gallery.ui.albums.thumbPx
import com.markfoundry.gallery.ui.albums.BarOrSelection
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.openInGridOrder
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.rememberTrashUndo
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Utilities > Tags: every tag with its photo count and newest photo, and one tag's photos in the normal grid. Rename, colour,
 * merge and delete live in each tag's options (long press a row, or its More button). Deleting or merging a tag never touches
 * a photo; both offer Undo. Sub-navigation is inside here (back from a tag's grid returns to the list).
 */
@Composable
fun TagsEntry(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
    startTagId: Long? = null,
) {
    val store = rememberTagStore()
    val snackbar = remember { SnackbarHostState() }
    // The Undo snackbar of a delete or merge is shown from here: deleting the open tag leaves its grid at once, and a scope
    // owned by the grid would be cancelled with it, and the Undo with it.
    val scope = rememberCoroutineScope()
    var openId by rememberSaveable { mutableStateOf(startTagId) }
    val motion = LocalMotion.current
    // Opened on one tag (from a tag chip in a photo's details): Back leaves, to the photo, instead of showing the list.
    val closeTag = { if (startTagId != null) onBack() else openId = null }
    BackHandler(enabled = openId != null) { closeTag() }
    // The database opens in a moment. Until it does the page is already there (its bar, and a bar that moves), never a blank screen;
    // the list then fades in over it.
    Crossfade(store, animationSpec = motion.effects(), label = "tagsStore") { opened ->
        if (opened == null) {
            TagsOpening(onBack)
        } else {
            AnimatedContent(openId, transitionSpec = { motion.fadeThrough() }, label = "tagsEntry") { id ->
                if (id == null) {
                    TagList(vm, opened, snackbar, scope, onOpenTag = { openId = it }, onBack = onBack)
                } else {
                    TagGrid(vm, settings, actions, opened, id, snackbar, scope, onOpen, onBack = closeTag)
                }
            }
        }
    }
}

/** The Tags page while its database opens: the same top bar, and a progress bar where the list will be. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagsOpening(onBack: () -> Unit) {
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    Scaffold(contentWindowInsets = WindowInsets(0), topBar = { PushedTopBar(title = "Tags", onBack = onBack, scroll = scroll) }) { padding ->
        LinearProgressIndicator(
            Modifier.padding(padding).fillMaxWidth().padding(horizontal = Spacing.screenMargin).semantics { contentDescription = "Opening your tags" },
        )
    }
}

/** What a tag's options ask for next. */
private sealed interface Ask {
    data class Rename(val tag: Tag) : Ask
    data class MergeInto(val tag: Tag) : Ask
    data class MergeConfirm(val from: Tag, val into: Tag) : Ask
    data class Delete(val tag: Tag, val count: Int) : Ask
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagList(
    vm: LibraryViewModel,
    store: TagStore,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onOpenTag: (Long) -> Unit,
    onBack: () -> Unit,
) {
    val library by store.flow.collectAsStateWithLifecycle()
    val unreadable by store.unreadable.collectAsStateWithLifecycle()
    val visible = rememberVisibleItems(vm)
    val summaries by produceState(emptyList<TagSummary>(), library, visible) { value = withContext(Dispatchers.Default) { library.summaries(visible) } }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val list = rememberLazyListState()
    var ask by remember { mutableStateOf<Ask?>(null) }
    var options by remember { mutableStateOf<Long?>(null) }
    var creating by remember { mutableStateOf(false) }
    val px = thumbPx(OrganizeSizes.listThumb)

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            PushedTopBar(
                title = "Tags",
                onBack = onBack,
                scroll = scroll,
                subtitle = TagText.libraryStatus(library.tags.size),
                actions = { ToolbarIconButton(ToolbarAction("New tag", Icons.Outlined.Add, { creating = true })) },
            )
        },
    ) { padding ->
        if (unreadable) {
            TagsUnreadable(store, Modifier.padding(padding).padding(horizontal = Spacing.screenMargin))
        } else if (library.tags.isEmpty()) {
            Column(Modifier.padding(padding)) {
                TagsKeptCopyNotice(store, Modifier.padding(horizontal = Spacing.screenMargin))
                EmptyState(
                    Icons.Outlined.Sell,
                    TagText.EMPTY_TITLE,
                    Modifier.weight(1f).appear(),
                    body = TagText.EMPTY_BODY,
                    actionLabel = "New tag",
                    onAction = { creating = true },
                )
            }
        } else {
            LazyColumn(
                state = list,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(
                    top = padding.calculateTopPadding() + Spacing.s,
                    start = Spacing.screenMargin,
                    end = Spacing.screenMargin,
                    bottom = barClearance() + Spacing.m,
                ),
                verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
            ) {
                if (library.keptCopy) item(key = "kept-copy") { TagsKeptCopyNotice(store) }
                itemsIndexed(summaries, key = { _, s -> s.tag.id }) { i, s ->
                    ThumbRow(
                        headline = s.tag.name,
                        supporting = TagText.photos(s.count),
                        shape = segmentShape(i, summaries.size),
                        onClick = { onOpenTag(s.tag.id) },
                        leading = { CoverThumb(s.cover, px, ListThumbShape, Modifier.size(OrganizeSizes.listThumb), empty = Icons.Outlined.Sell) },
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (s.tag.colour > 0) ColourDot(s.tag.colour, Spacing.m)
                                ToolbarIconButton(ToolbarAction("Options for ${s.tag.name}", Icons.Outlined.MoreVert, { options = s.tag.id }))
                            }
                        },
                        modifier = itemMotion(),
                    )
                }
            }
        }
    }

    options?.let { id ->
        val tag = library.tag(id)
        if (tag == null) {
            options = null
        } else {
            TagOptionsSheet(tag, summaries.firstOrNull { it.tag.id == id }?.count ?: 0, store, library, scope, onDismiss = { options = null }, onAsk = { ask = it; options = null })
        }
    }
    if (creating) {
        NameDialog(
            title = "New tag",
            label = "Tag name",
            initial = "",
            problem = { library.nameProblem(it) },
            confirm = "Create",
            onDismiss = { creating = false },
            onConfirm = { name ->
                creating = false
                scope.launch { store.edit { it.create(name) } }
            },
        )
    }
    TagAsks(ask, { ask = it }, library, summaries, store, snackbar, scope)
}

/** The tag's photos in the normal grid (selection, the floating toolbar, the viewer), newest first and grouped by month. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagGrid(
    vm: LibraryViewModel,
    settings: AppSettings,
    actions: MediaActions,
    store: TagStore,
    id: Long,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
    onOpen: (items: List<MediaItem>, index: Int) -> Unit,
    onBack: () -> Unit,
) {
    val library by store.flow.collectAsStateWithLifecycle()
    val tag = library.tag(id)
    // A tag deleted or merged away (from here, or by Undo elsewhere) leaves the screen.
    LaunchedEffect(tag == null) { if (tag == null) onBack() }
    if (tag == null) return
    val allState = vm.items.collectAsStateWithLifecycle()
    val all by allState
    val visible = rememberVisibleItems(vm)
    val photos by produceState(emptyList<MediaItem>(), library, visible, id) {
        value = withContext(Dispatchers.Default) { Sorting.apply(library.itemsWith(id, visible), SortKey.TAKEN, descending = true) }
    }
    val gridSettings = remember(settings) { settings.copy(sortKey = SortKey.TAKEN, sortDescending = true, grouping = Granularity.MONTH) }
    val selection = rememberSelectionState()
    val grid = rememberLazyGridState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val undo = rememberTrashUndo(snackbar, actions, allState)
    var options by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    val summaries by produceState(emptyList<TagSummary>(), library, visible) { value = withContext(Dispatchers.Default) { library.summaries(visible) } }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            BarOrSelection(selection, photos) {
                PushedTopBar(
                    title = tag.name,
                    onBack = onBack,
                    scroll = scroll,
                    subtitle = TagText.photos(photos.size),
                    subtitleFade = rememberSubtitleFade(grid),
                    actions = { ToolbarIconButton(ToolbarAction("Options for ${tag.name}", Icons.Outlined.MoreVert, { options = true })) },
                )
            }
        },
    ) { padding ->
        if (photos.isEmpty()) {
            EmptyState(Icons.Outlined.Sell, TagText.NO_PHOTOS_TITLE, Modifier.padding(padding).appear(), body = TagText.NO_PHOTOS_BODY)
        } else {
            MediaGrid(
                items = photos,
                settings = gridSettings,
                onOpen = { openInGridOrder(photos, it, settings.gridDirection, onOpen) },
                modifier = Modifier.fadeInOnChange(id),
                selection = selection,
                state = grid,
                contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = barClearance() + Spacing.m),
                grouped = true,
                showFavoriteBadge = LocalLookTokens.current.showFavoriteBadge,
                fastScroll = settings.fastScroller,
                direction = settings.gridDirection,
            )
        }
    }
    SelectionActionsHost(selection, photos, settings, actions, snackbar, onTrashed = undo::onTrashed)
    if (options) TagOptionsSheet(tag, photos.size, store, library, scope, onDismiss = { options = false }, onAsk = { ask = it; options = false })
    TagAsks(ask, { ask = it }, library, summaries, store, snackbar, scope)
}

/** The visible library (hidden albums left out, as in Search and the collections). */
@Composable
private fun rememberVisibleItems(vm: LibraryViewModel): List<MediaItem> {
    val context = LocalContext.current
    val all by vm.items.collectAsStateWithLifecycle()
    val prefs by remember(context) { OrganizeStores.albumPrefs(context) }.flow.collectAsStateWithLifecycle()
    return remember(all, prefs.hidden) { Albums.visibleItems(all.orEmpty(), prefs.hidden) }
}

/** A tag's options: its colour, then rename, merge into another tag and delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TagOptionsSheet(
    tag: Tag,
    count: Int,
    store: TagStore,
    library: TagLibrary,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
    onAsk: (Ask) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
    ) {
        Column(Modifier.navigationBarsPadding().padding(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.l)) {
            Row(Modifier.padding(start = Spacing.xs, bottom = Spacing.s), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                TagMark(tag.colour)
                Column {
                    if (LocalUiStyle.current.isDot) {
                        DotHeading(tag.name)
                    } else {
                        Text(tag.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    }
                    Text(TagText.photos(count), style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                dotCase("Colour"),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = Spacing.xs, top = Spacing.xs),
            )
            LabelPicker(tag.colour.takeIf { it > 0 }, { n -> scope.launch { store.edit { it.recolour(tag.id, n) } } }, Modifier.padding(bottom = Spacing.s))
            val others = library.tags.size > 1
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap)) {
                SegmentedListItem("Rename", segmentShape(0, 3), icon = Icons.Outlined.Edit, onClick = { onAsk(Ask.Rename(tag)) })
                SegmentedListItem(
                    "Merge into another tag",
                    segmentShape(1, 3),
                    icon = Icons.Outlined.CallMerge,
                    enabled = others,
                    supporting = if (others) null else "Make a second tag first",
                    onClick = { onAsk(Ask.MergeInto(tag)) },
                )
                SegmentedListItem(
                    "Delete tag",
                    segmentShape(2, 3),
                    icon = Icons.Outlined.DeleteOutline,
                    supporting = "The photos stay as they are",
                    onClick = { onAsk(Ask.Delete(tag, count)) },
                )
            }
        }
    }
}

/** Picks the tag [from] is merged into (every other tag, most used first). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MergePicker(from: Tag, summaries: List<TagSummary>, onPick: (Tag) -> Unit, onDismiss: () -> Unit) {
    val choices = remember(summaries) {
        summaries.filter { it.tag.id != from.id }.sortedWith(compareByDescending<TagSummary> { it.count }.thenBy { TagNames.key(it.tag.name) })
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = choices.size <= MERGE_SHORT_LIST),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
        ) {
            item(key = "title") {
                Column(Modifier.padding(start = Spacing.xs, bottom = Spacing.sm)) {
                    if (LocalUiStyle.current.isDot) {
                        DotHeading("Merge into")
                    } else {
                        Text("Merge into", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                    }
                    Text("“${from.name}” goes, its photos get the tag you pick", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            itemsIndexed(choices, key = { _, s -> s.tag.id }) { i, s ->
                ThumbRow(
                    headline = s.tag.name,
                    supporting = TagText.photos(s.count),
                    shape = segmentShape(i, choices.size),
                    onClick = { onPick(s.tag) },
                    leading = { TagMark(s.tag.colour) },
                    modifier = itemMotion(),
                )
            }
        }
    }
}

private const val MERGE_SHORT_LIST = 5

/** The dialogs and pickers tag options lead to: rename, merge (pick, confirm) and delete, with Undo for the last two. */
@Composable
private fun TagAsks(
    ask: Ask?,
    setAsk: (Ask?) -> Unit,
    library: TagLibrary,
    summaries: List<TagSummary>,
    store: TagStore,
    snackbar: SnackbarHostState,
    scope: CoroutineScope,
) {
    // Undo is a set of reverse operations applied to the library as it is when the button is tapped (TagLibrary.undo), so a
    // rename or a photo that moved meanwhile is kept, and no tag id is ever given to a different tag.
    suspend fun showUndo(message: String, undo: TagUndo?) {
        if (undo == null) return
        snackbar.currentSnackbarData?.dismiss()
        val r = snackbar.showSnackbar(message, actionLabel = "Undo", duration = SnackbarDuration.Long)
        if (r == SnackbarResult.ActionPerformed) store.edit { it.undo(undo) }
    }
    when (ask) {
        null -> Unit
        is Ask.Rename -> NameDialog(
            title = "Rename tag",
            label = "Tag name",
            initial = ask.tag.name,
            problem = { library.nameProblem(it, exceptId = ask.tag.id) },
            confirm = "Rename",
            onDismiss = { setAsk(null) },
            onConfirm = { name ->
                scope.launch { store.edit { it.rename(ask.tag.id, name) } }
                setAsk(null)
            },
        )
        is Ask.MergeInto -> MergePicker(ask.tag, summaries, onPick = { into -> setAsk(Ask.MergeConfirm(ask.tag, into)) }, onDismiss = { setAsk(null) })
        is Ask.MergeConfirm -> AlertDialog(
            onDismissRequest = { setAsk(null) },
            shape = GalleryShape.xl,
            title = { Text(TagText.mergeTitle(ask.from.name, ask.into.name)) },
            text = { Text(TagText.mergeBody(ask.from.name, ask.into.name)) },
            confirmButton = {
                Button(onClick = {
                    setAsk(null)
                    scope.launch {
                        val change = store.edit { it.merge(ask.from.id, ask.into.id) }
                        showUndo("Merged “${ask.from.name}” into “${ask.into.name}”", change?.undo)
                    }
                }) { Text(dotCase("Merge")) }
            },
            dismissButton = { TextButton(onClick = { setAsk(null) }) { Text(dotCase("Cancel")) } },
        )
        is Ask.Delete -> AlertDialog(
            onDismissRequest = { setAsk(null) },
            shape = GalleryShape.xl,
            title = { Text(TagText.deleteTitle(ask.tag.name)) },
            text = { Text(TagText.deleteBody(ask.count)) },
            confirmButton = {
                Button(onClick = {
                    setAsk(null)
                    scope.launch {
                        val change = store.edit { it.delete(ask.tag.id) }
                        showUndo("Tag “${ask.tag.name}” deleted", change?.undo)
                    }
                }) { Text(dotCase("Delete tag")) }
            },
            dismissButton = { TextButton(onClick = { setAsk(null) }) { Text(dotCase("Cancel")) } },
        )
    }
}
