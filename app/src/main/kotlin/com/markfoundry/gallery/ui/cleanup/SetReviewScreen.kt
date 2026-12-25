package com.markfoundry.gallery.ui.cleanup

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import coil3.compose.AsyncImage
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.CleanupKind
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.aboveBar
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.SnackbarHost
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotPickSpec
import com.markfoundry.gallery.ui.components.dot.dotTileLayer
import com.markfoundry.gallery.ui.components.dot.drawDotSelection
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.Corners
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import com.markfoundry.gallery.ui.thumbs.MediaThumb
import kotlinx.coroutines.launch

private val ReviewSaver = Saver<androidx.compose.runtime.MutableState<SetReview>, List<Any>>(
    save = { it.value.save() },
    restore = { mutableStateOf(SetReview.restore(it)) },
)

/**
 * Duplicates and Similar shots (design 5.35): a list of sets, each a row of 132 dp tiles with the suggested keeper
 * first carrying "Keep" (duplicates) or "Best" (similar). Duplicates start with every other copy selected, Similar with
 * nothing. Tap toggles (the ring and check animate); long press opens the compare view, which pages through that set
 * only and has "Keep this one". Selecting the last item of a set is refused once with "Nothing will be kept from this
 * set" and a shake; a second tap takes it. The floating button always says what it moves ("Move 117 to Trash,
 * 1.1 GB"); everything goes to Trash ([MediaActions.trash]), then sets collapse out and a snackbar offers Undo, which
 * also puts the selection back. Each set's menu has "Move the rest to Trash" and "Ignore this set"; the bar's menu has
 * "Select all suggested" and "Clear selection". [sets] null: the category is still being checked (skeleton rows).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SetReviewScreen(
    kind: CleanupKind,
    sets: List<ReviewSet>?,
    actions: MediaActions,
    library: () -> List<MediaItem>?,
    onIgnore: (key: String, ignored: Boolean) -> Unit,
    onPlay: ((MediaItem) -> Unit)?,
    onBack: () -> Unit,
) {
    val duplicates = kind == CleanupKind.DUPLICATES
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val snackbar = remember { SnackbarHostState() }
    val undo = rememberCleanupUndo(snackbar, actions, library)
    val haptics = LocalHaptics.current
    val stateHolder = rememberSaveable(saver = ReviewSaver) { mutableStateOf(SetReview()) }
    var stored by stateHolder
    val shown = sets.orEmpty()
    var undoing by remember { mutableStateOf<PendingUndo?>(null) }
    val back = remember(shown, undoing) { undoing?.takeIf { it.isBackIn(shown) } }
    // Seeding is part of reading, so the first frame already shows the pre-selection (no checks popping in late).
    // An undo lands in the same frame its items come back, so they return with the checks they had.
    val review = remember(stored, shown, back) {
        (back?.let { stored.undo(it.before, it.sets) } ?: stored).prepare(shown, preselect = duplicates)
    }
    SideEffect {
        if (review != stored) stored = review
        if (back != null) undoing = null
    }
    var compare by remember { mutableStateOf<Pair<String, Int>?>(null) }
    val chosen = remember(review, shown) { review.trashable(shown) }
    val toolbarKey = remember { Any() }

    fun trash(items: List<MediaItem>) {
        if (items.isEmpty()) return
        val before = review
        val ids = items.mapTo(HashSet(items.size)) { it.id }
        val touched = shown.filter { set -> set.items.any { it.id in ids } }
        actions.trash(items)
        // The selection stays until the library confirms (5.46: a cancelled system dialog keeps it).
        undo.onTrashed(items) { undoing = PendingUndo(before, touched, ids) }
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(snackbar, Modifier.aboveBar()) },
        topBar = {
            PushedTopBar(
                kind.title,
                onBack,
                scroll,
                subtitle = if (shown.isEmpty()) null else CleanupText.setsSubtitle(shown),
                actions = {
                    if (shown.isNotEmpty()) {
                        Menu(
                            listOf(
                                ToolbarAction("Select all suggested", Icons.Outlined.DoneAll, { stored = review.selectSuggested(shown) }),
                                ToolbarAction("Clear selection", Icons.Outlined.ClearAll, { stored = review.clear() }, enabled = review.selected.isNotEmpty()),
                            ),
                        )
                    }
                },
            )
        },
    ) { padding ->
        val motion = LocalMotion.current
        AnimatedContent(
            targetState = when {
                sets == null -> SetsState.LOADING
                shown.isEmpty() -> SetsState.DONE
                else -> SetsState.SETS
            },
            transitionSpec = { fadeIn(motion.effects()) togetherWith fadeOut(motion.effects()) },
            label = "sets",
        ) { state ->
            when (state) {
                SetsState.LOADING -> SetSkeleton(Modifier.padding(top = padding.calculateTopPadding()))
                SetsState.DONE -> EmptyState(
                    Icons.Outlined.CheckCircle,
                    if (duplicates) "All duplicates reviewed" else "All similar shots reviewed",
                    Modifier.padding(padding).appear(),
                )
                SetsState.SETS -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = padding.calculateTopPadding() + Spacing.s, bottom = barClearance() + Spacing.m),
                    verticalArrangement = Arrangement.spacedBy(Spacing.l),
                ) {
                    itemsIndexed(shown, key = { _, s -> s.key }, contentType = { _, _ -> "set" }) { i, set ->
                        SetBlock(
                            kind = kind,
                            set = set,
                            index = i,
                            count = shown.size,
                            review = review,
                            onToggle = { id ->
                                val (next, result) = review.toggle(set, id)
                                stored = next
                                if (result == Toggle.REFUSED) haptics.perform(HapticFeedbackType.Reject)
                                result
                            },
                            onCompare = { at ->
                                haptics.perform(HapticFeedbackType.LongPress)
                                compare = set.key to at
                            },
                            onTrashRest = { trash(review.rest(set)) },
                            onIgnore = {
                                val before = review
                                onIgnore(set.key, true)
                                undo.notice("Ignored this set", "Undo") {
                                    onIgnore(set.key, false)
                                    undoing = PendingUndo(before, listOf(set), set.items.mapTo(HashSet()) { it.id })
                                }
                            },
                            modifier = itemMotion(),
                        )
                    }
                }
            }
        }
    }

    BarToolbar(toolbarKey, visible = chosen.isNotEmpty() && compare == null) {
        MoveToTrashToolbar(chosen.size, chosen.sumOf { it.sizeBytes }) { trash(chosen) }
    }

    val open = compare?.let { (key, at) -> shown.firstOrNull { it.key == key }?.let { set -> set to at } }
    ComparePager(
        request = open?.let { (set, at) -> CompareRequest(set.items, at) },
        onClose = { compare = null },
        badge = { item ->
            val set = open?.first
            if (set != null && review.keeperOf(set) == item.id) (if (duplicates) "Keep" else "Best") else null
        },
        onPlay = onPlay,
    ) { item ->
        Button(
            onClick = {
                open?.first?.let { set -> stored = review.keep(set, item.id) }
                compare = null
            },
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Text(dotCase("Keep this one"), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
    }
}

private enum class SetsState { LOADING, DONE, SETS }

/** "Set 1 of 97" and "3 copies, 9 MB", the set's menu, the warning when nothing would be kept, and the tiles. */
@Composable
private fun SetBlock(
    kind: CleanupKind,
    set: ReviewSet,
    index: Int,
    count: Int,
    review: SetReview,
    onToggle: (Long) -> Toggle,
    onCompare: (Int) -> Unit,
    onTrashRest: () -> Unit,
    onIgnore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val keeper = review.keeperOf(set)
    val dot = LocalUiStyle.current.isDot
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = Spacing.screenMargin, end = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                val title = "Set ${index + 1} of $count"
                if (dot) {
                    // Dot: the title in dot type when it fits (it falls back to mono text when it does not); the column is the heading.
                    DotText(title, DotType.header, spoken = title, fallback = MaterialTheme.typography.titleSmall)
                } else {
                    Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(CleanupText.setLine(kind, set), style = MaterialTheme.typography.bodySmall.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Menu(
                listOf(
                    ToolbarAction("Move the rest to Trash", Icons.Outlined.DeleteOutline, onTrashRest),
                    ToolbarAction("Ignore this set", Icons.Outlined.VisibilityOff, onIgnore),
                ),
                label = "Set ${index + 1} options",
            )
        }
        AnimatedVisibility(
            review.warns(set),
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effects()),
        ) {
            Row(
                Modifier.padding(start = Spacing.screenMargin, end = Spacing.screenMargin, top = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.s),
            ) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(Spacing.m + Spacing.xs / 2))
                Text("Nothing will be kept from this set", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        LazyRow(
            Modifier.padding(top = Spacing.s),
            contentPadding = PaddingValues(horizontal = Spacing.screenMargin),
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            itemsIndexed(set.items, key = { _, it -> it.id }) { i, item ->
                SetTile(
                    kind = kind,
                    item = item,
                    index = i,
                    count = set.items.size,
                    keeper = item.id == keeper,
                    selected = item.id in review.selected,
                    onToggle = { onToggle(item.id) },
                    onCompare = { onCompare(i) },
                )
            }
        }
    }
}

/**
 * A 132 dp set tile (5.35, selection look of 2.9): selected tiles shrink to 0.84 with 16 dp corners, a 3 dp `primary`
 * ring 3 dp out and a filled check; others show the white ring. The keeper carries its pill bottom start. Two caption
 * lines: the folder, then the dimensions (or the size). Dot: the grid's own selection (DESIGN-DOT 5, "Tile selection"),
 * a square photo that steps inward inside a frame, with its check drawn over it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SetTile(
    kind: CleanupKind,
    item: MediaItem,
    index: Int,
    count: Int,
    keeper: Boolean,
    selected: Boolean,
    onToggle: () -> Toggle,
    onCompare: () -> Unit,
) {
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val shake = remember { Shake() }
    val shakePx = with(LocalDensity.current) { CleanupSpec.shake.toPx() }
    val dot = LocalUiStyle.current.isDot
    // Standard's shrink, round corners and ring; they stay still under Dot, which draws its own selection below.
    val scale by animateFloatAsState(if (selected && !dot) SELECTED_SCALE else 1f, motion.spatialFast(), label = "tileScale")
    val corner by animateDpAsState(if (selected && !dot) Corners.m else Corners.s, motion.spatialFast(), label = "tileCorner")
    val ring by animateFloatAsState(if (selected && !dot) 1f else 0f, motion.effects(), label = "ring")
    // Dot: one selection progress, read while drawing, drives the step inward and the check (7.D4).
    val picked = if (dot) animateFloatAsState(if (selected) 1f else 0f, dotPickSpec(motion.reduced), label = "dotPick") else null
    val tick = rememberVectorPainter(Icons.Outlined.Check)
    val primary = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val paper = MaterialTheme.colorScheme.surface
    val interaction = remember { MutableInteractionSource() }
    val description = CleanupText.setTile(kind, item, index, count, keeper, selected)
    val px = with(LocalDensity.current) { CleanupSpec.setTile.roundToPx() }
    Column(Modifier.width(CleanupSpec.setTile)) {
        Box(
            Modifier
                .size(CleanupSpec.setTile)
                .offset { IntOffset(shake.offset.value.toInt(), 0) }
                .pressScale(interaction)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = ripple(),
                    onClickLabel = if (selected) "Keep" else "Select for Trash",
                    onLongClickLabel = "Compare",
                    onClick = {
                        if (onToggle() == Toggle.REFUSED) scope.launch { shake.run(shakePx, motion.reduced) }
                    },
                    onLongClick = onCompare,
                )
                .semantics {
                    contentDescription = description
                    role = Role.Checkbox
                    toggleableState = ToggleableState(selected)
                },
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    // The ring sits 3 dp outside the shrunken photo, so it is drawn by the unscaled box (Dot: the frame and the check).
                    .then(
                        if (picked != null) {
                            Modifier.drawWithContent {
                                drawContent()
                                drawDotSelection(picked.value, 1f, ink, paper, tick)
                            }
                        } else {
                            Modifier.drawBehind {
                                if (ring <= 0f) return@drawBehind
                                val stroke = CleanupSpec.ring.toPx()
                                val out = stroke * 1.5f
                                val w = size.width * scale + out * 2
                                val h = size.height * scale + out * 2
                                drawRoundRect(
                                    color = primary.copy(alpha = ring),
                                    topLeft = Offset((size.width - w) / 2, (size.height - h) / 2),
                                    size = Size(w, h),
                                    cornerRadius = CornerRadius(corner.toPx() * scale + out),
                                    style = Stroke(stroke),
                                )
                            }
                        },
                    )
                    .graphicsLayer {
                        if (picked != null) {
                            dotTileLayer(picked.value, 1f, Corners.none)
                            return@graphicsLayer
                        }
                        scaleX = scale
                        scaleY = scale
                        clip = true
                        shape = RoundedCornerShape(corner)
                    },
            ) {
                Placeholder(Modifier.fillMaxSize(), RoundedCornerShape(corner))
                AsyncImage(model = MediaThumb(item.uri, px), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                TilePill(keeper && !selected, if (kind == CleanupKind.DUPLICATES) "Keep" else "Best", Modifier.align(Alignment.BottomStart).padding(CleanupSpec.pillInset))
            }
            if (!dot) PhotoCheck(selected, Modifier.align(Alignment.TopStart).padding(Spacing.s))
        }
        Text(
            CleanupText.folder(item),
            style = MaterialTheme.typography.bodySmall.monoIfDot(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Spacing.xs + Spacing.xs / 2, start = Spacing.xs),
        )
        Text(
            CleanupText.dimensions(item),
            style = MaterialTheme.typography.bodySmall.monoIfDot(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Spacing.xs),
        )
    }
}

/** The keeper's pill pops in and out as the keeper changes or is selected. */
@Composable
private fun TilePill(visible: Boolean, text: String, modifier: Modifier) {
    val motion = LocalMotion.current
    AnimatedVisibility(
        visible,
        enter = fadeIn(motion.effects()) + scaleIn(motion.spatialFast(), initialScale = PILL_FROM),
        exit = fadeOut(motion.effectsFast()) + scaleOut(motion.spatialFast(), targetScale = PILL_FROM),
        modifier = modifier,
    ) { KeepPill(text) }
}

/** A selected tile shrinks to this (design 2.9). */
private const val SELECTED_SCALE = 0.84f
private const val PILL_FROM = 0.6f

/** Skeleton rows while the category is still being checked (5.35: "Loading sets: skeleton rows"). */
@Composable
private fun SetSkeleton(modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().padding(top = Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.l)) {
        repeat(SKELETON_SETS) {
            Column(Modifier.padding(horizontal = Spacing.screenMargin)) {
                Placeholder(Modifier.width(CleanupSpec.setTile * 0.7f).height(Spacing.m), RoundedCornerShape(Spacing.xs))
                Placeholder(Modifier.padding(top = Spacing.xs).width(CleanupSpec.setTile * 0.5f).height(Spacing.sm), RoundedCornerShape(Spacing.xs))
                Row(Modifier.padding(top = Spacing.s), horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                    repeat(SKELETON_TILES) { Placeholder(Modifier.size(CleanupSpec.setTile)) }
                }
            }
        }
    }
}

private const val SKELETON_SETS = 3
private const val SKELETON_TILES = 3

/** An overflow button with a menu of [items] (design 6.6: 48 dp items with leading icons). */
@Composable
internal fun Menu(items: List<ToolbarAction>, label: String = "More options") {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction(label, Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (a in items) {
                DropdownMenuItem(
                    text = { Text(a.label) },
                    leadingIcon = { Icon(a.icon, contentDescription = null) },
                    enabled = a.enabled,
                    onClick = {
                        open = false
                        a.onClick()
                    },
                )
            }
        }
    }
}
