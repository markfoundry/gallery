package com.markfoundry.gallery.ui.people

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import com.markfoundry.gallery.ml.BannerAction
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.ui.albums.PushedTopBar
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.EmptyState
import com.markfoundry.gallery.ui.components.EmptyTone
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.pressScale
import com.markfoundry.gallery.ui.theme.DotSizes
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.LocalWidthClass
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.WidthClass
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * People: grid (design 5.24). The scan banner while the scan is incomplete, then everyone grouped, most photographed
 * first, as round face crops. Long press selects; two or more can be merged, any can be hidden. Search filters names.
 * [seen] remembers which people have already appeared, so only new ones fade and scale in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeopleGridScreen(
    controller: PeopleController,
    state: PeopleState,
    gridState: LazyGridState,
    seen: MutableSet<Long>,
    onBack: () -> Unit,
    onPerson: (id: Long, focusName: Boolean) -> Unit,
    onHidden: () -> Unit,
    onSettings: () -> Unit,
) {
    val motion = LocalMotion.current
    val haptics = LocalHaptics.current
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<Long>()) }
    var confirmMerge by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    val all = state.people
    val people = remember(all, query) { all?.let { PeopleOrder.filter(it, query.orEmpty()) } }
    val scanNow = rememberScanNow(controller::scanNow)
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val toolbarKey = remember { Any() }

    // People can leave while selected (merged, hidden from another screen): keep only those still here.
    LaunchedEffect(all) {
        if (all != null) selected = selected.filter { id -> all.any { it.id == id } }
    }

    fun clearSelection() {
        selecting = false
        selected = emptyList()
    }

    fun toggle(id: Long) {
        selected = if (id in selected) selected - id else selected + id
    }

    BackHandler(enabled = selecting) { clearSelection() }
    BackHandler(enabled = !selecting && query != null) { query = null }

    Column(Modifier.fillMaxSize()) {
        AnimatedContent(selecting, transitionSpec = { motion.fadeThrough() }, label = "peopleBar") { on ->
            if (on) {
                val everyone = people.orEmpty()
                val allChosen = everyone.isNotEmpty() && everyone.all { it.id in selected }
                PeopleSelectionBar(
                    count = selected.size,
                    onClose = ::clearSelection,
                    action = if (allChosen) "Select none" else "Select all",
                    onAction = { selected = if (allChosen) emptyList() else everyone.map { it.id } },
                )
            } else {
                PushedTopBar(
                    "People", onBack, scroll,
                    actions = {
                        ToolbarIconButton(ToolbarAction("Search people", Icons.Outlined.Search, { query = if (query == null) "" else null }))
                        PeopleMenu(
                            listOf(
                                MenuEntry("Select", Icons.Outlined.CheckBox) { selecting = true },
                                MenuEntry("Hidden people", Icons.Outlined.VisibilityOff, onClick = onHidden),
                                MenuEntry("People settings", Icons.Outlined.Settings, onClick = onSettings),
                            ),
                        )
                    },
                )
            }
        }
        AnimatedVisibility(
            visible = query != null && !selecting,
            enter = expandVertically(motion.spatial()) + fadeIn(motion.effects()),
            exit = shrinkVertically(motion.spatial()) + fadeOut(motion.effectsFast()),
        ) {
            NameFilterField(query.orEmpty(), onChange = { query = it }, onClose = { query = null })
        }
        val banner = state.banner
        val missing = state.missing
        val onBannerAction: (BannerAction) -> Unit = { a ->
            when (a) {
                BannerAction.SCAN_NOW -> scanNow()
                BannerAction.PAUSE, BannerAction.CANCEL -> controller.pause()
            }
        }
        when {
            people == null -> PlaceholderGrid()
            all.isNullOrEmpty() -> Column(Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = missing != null,
                    enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
                    exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial()),
                ) {
                    missing?.let { MissingPhotosBanner(it, { confirmForget = true }, Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s)) }
                }
                AnimatedVisibility(
                    visible = banner != null,
                    enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
                    exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial()),
                ) {
                    banner?.let { ScanProgressBanner(it, state.scanRunning, onBannerAction, Modifier.padding(horizontal = Spacing.screenMargin, vertical = Spacing.s)) }
                }
                if (state.scanComplete && banner == null) {
                    EmptyState(Icons.Outlined.People, "No people found", body = "Photos with faces will be grouped here.", modifier = Modifier.weight(1f))
                } else {
                    EmptyState(
                        Icons.Outlined.Face, "Looking through your photos",
                        body = "People appear here as they are found. You can keep using the app.",
                        tone = EmptyTone.WORKING,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            people.isEmpty() -> EmptyState(
                Icons.Outlined.SearchOff, "No one called “${query.orEmpty().trim()}”",
                body = "Only people with a name can be found by name.",
            )
            else -> {
                val firstLoad = remember { seen.isEmpty() }
                LazyVerticalGrid(
                    state = gridState,
                    columns = if (LocalWidthClass.current == WidthClass.COMPACT) GridCells.Fixed(COLUMNS) else GridCells.Adaptive(PeopleSizes.gridFace + Spacing.xl),
                    contentPadding = PaddingValues(start = Spacing.sm, end = Spacing.sm, top = Spacing.s, bottom = Spacing.l),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    modifier = Modifier.fillMaxSize().nestedScroll(scroll.nestedScrollConnection),
                ) {
                    if (missing != null) {
                        item(key = "missing", span = { GridItemSpan(maxLineSpan) }, contentType = "banner") {
                            MissingPhotosBanner(missing, { confirmForget = true }, itemMotion().padding(horizontal = Spacing.xs, vertical = Spacing.xs))
                        }
                    }
                    if (banner != null) {
                        item(key = "banner", span = { GridItemSpan(maxLineSpan) }, contentType = "banner") {
                            ScanProgressBanner(banner, state.scanRunning, onBannerAction, itemMotion().padding(horizontal = Spacing.xs, vertical = Spacing.xs))
                        }
                    }
                    itemsIndexed(people, key = { _, p -> p.id }, contentType = { _, _ -> "person" }) { i, p ->
                        PersonCell(
                            controller, p,
                            selected = p.id in selected,
                            selecting = selecting,
                            onClick = { if (selecting) toggle(p.id) else onPerson(p.id, false) },
                            onAddName = { onPerson(p.id, true) },
                            onLongClick = {
                                if (!selecting) haptics.perform(HapticFeedbackType.LongPress)
                                selecting = true
                                toggle(p.id)
                            },
                            modifier = itemMotion().arrive(p.id, i, seen, firstLoad),
                        )
                    }
                }
            }
        }
    }

    // Design 5.24: with two or more selected the toolbar offers Merge; with any selected, Hide.
    BarToolbar(toolbarKey, visible = selecting && selected.isNotEmpty()) {
        val hide = ToolbarAction("Hide", Icons.Outlined.VisibilityOff, {
            controller.setHidden(selected, true)
            clearSelection()
        })
        if (selected.size >= 2) {
            SelectionToolbar(primary = ToolbarAction("Merge", Icons.Outlined.Merge, { confirmMerge = true }), actions = listOf(hide))
        } else {
            SelectionToolbar(primary = hide, actions = emptyList())
        }
    }

    if (confirmMerge) {
        val chosen = all.orEmpty().filter { it.id in selected }
        AlertDialog(
            onDismissRequest = { confirmMerge = false },
            title = { Text(PeopleText.mergeTitle(chosen.size)) },
            text = { Text("Their photos will be shown together. You can undo this from the person's page.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmMerge = false
                    PeopleOrder.mergeTarget(chosen)?.let { target -> controller.merge(target.id, chosen.map { it.id } - target.id, target.name) }
                    clearSelection()
                }) { Text(dotCase("Merge")) }
            },
            dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text(dotCase("Cancel")) } },
        )
    }

    val held = state.missing
    if (confirmForget && held != null) {
        ForgetMissingDialog(
            held,
            onDismiss = { confirmForget = false },
            onForget = {
                confirmForget = false
                controller.forgetMissing()
            },
        )
    }
}

private const val COLUMNS = 3

/** One person: their face, "Add name" in the accent colour (a dotted capsule under Dot) for unnamed groups, and how many photos. */
@Composable
private fun PersonCell(
    controller: PeopleController,
    p: PersonSummary,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onAddName: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { controller.face(it) } }
    val interaction = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .pressScale(interaction)
            .clip(containerShape(GalleryShape.l))
            .combinedClickable(interaction, ripple(), onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .semantics(mergeDescendants = true) {
                contentDescription = PeopleText.cell(p)
                if (selecting) stateDescription = if (selected) "Selected" else "Not selected"
                if (p.name == null && !selecting) customActions = listOf(CustomAccessibilityAction("Add name") { onAddName(); true })
            }
            .padding(vertical = Spacing.s, horizontal = Spacing.xs),
    ) {
        Box {
            FaceAvatar(face, PeopleSizes.gridFace, Modifier.sharedFace(p.id), selected = selected, selectable = selecting)
            // Dot draws its own round check inside the avatar (a Filled icon for "on" is not Dot).
            if (!dot) {
                // The plain (not ColumnScope) AnimatedVisibility: this sits in a Box.
                androidx.compose.animation.AnimatedVisibility(
                    visible = selected,
                    enter = scaleIn(motion.spatialFast(), initialScale = CHECK_FROM) + fadeIn(motion.effectsFast()),
                    exit = scaleOut(motion.spatialFast(), targetScale = CHECK_FROM) + fadeOut(motion.effectsFast()),
                    modifier = Modifier.align(Alignment.TopEnd),
                ) {
                    Icon(
                        Icons.Filled.CheckCircle, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.background(MaterialTheme.colorScheme.background, CircleShape).size(Spacing.l),
                    )
                }
            }
        }
        Text(
            // Mono labels are upper case under Dot (CoverCard's names too): a name next to "ADD NAME" must not be mixed case.
            dotCase(p.name ?: "Add name"),
            style = MaterialTheme.typography.titleSmall,
            color = if (p.name == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            // Design 5.24: tapping "Add name" opens the person page with the name field focused. Named or not, the line
            // is a 48 dp row (design 8), so "Add name" is a full target and the cells of a row line up.
            modifier = Modifier
                .then(
                    if (p.name == null && !selecting) {
                        Modifier.clip(if (dot) CircleShape else GalleryShape.s).clickable(onClickLabel = "Add name", role = Role.Button, onClick = onAddName)
                            .padding(horizontal = Spacing.s)
                    } else {
                        Modifier
                    },
                )
                .heightIn(min = Spacing.touchTarget)
                .wrapContentHeight()
                .then(if (p.name == null && !selecting) Modifier.dotCue() else Modifier),
        )
        Text(
            PeopleText.number(p.photoCount),
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum").monoIfDot(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

private const val CHECK_FROM = 0.5f

/**
 * New people fade and scale in from 0.9 (design 5.24): on the first load in a 30 ms stagger, later as they are found.
 * People already shown once in this visit do not animate again (scrolling back, coming back from a person).
 */
@Composable
private fun Modifier.arrive(id: Long, index: Int, seen: MutableSet<Long>, firstLoad: Boolean): Modifier {
    val motion = LocalMotion.current
    val fresh = remember(id) { seen.add(id) && !motion.reduced }
    val alpha = remember(id) { Animatable(if (fresh) 0f else 1f) }
    val scale = remember(id) { Animatable(if (fresh) ARRIVE_FROM else 1f) }
    LaunchedEffect(id) {
        if (alpha.value < 1f) {
            delay(Arrivals.delayMs(index, firstLoad))
            launch { alpha.animateTo(1f, motion.effects()) }
            scale.animateTo(1f, motion.spatial())
        }
    }
    return graphicsLayer {
        this.alpha = alpha.value
        scaleX = scale.value
        scaleY = scale.value
    }
}

private const val ARRIVE_FROM = 0.9f

/** The name filter under the bar: a round field (design 5.24 "search filters names"), focused when it opens. */
@Composable
private fun NameFilterField(text: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val dot = LocalUiStyle.current.isDot
    Surface(
        shape = GalleryShape.full,
        color = containerFill(MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.screenMargin, vertical = Spacing.xs)
            // An input's border is `outline` (3:1), not the hairline of a container (DESIGN-DOT 3.1).
            .then(if (dot) Modifier.border(DotSizes.outline, MaterialTheme.colorScheme.outline, CircleShape) else Modifier),
    ) {
        Row(Modifier.heightIn(min = Spacing.touchTarget).padding(start = Spacing.m), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = Spacing.sm), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Text("Search names", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                BasicTextField(
                    value = text,
                    onValueChange = onChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Search names" },
                )
            }
            ToolbarIconButton(ToolbarAction("Close search", Icons.Outlined.Close, onClose))
        }
    }
}

/** First load (design 5.46): faces and names as placeholders in the final layout, no spinner and no shimmer. */
@Composable
internal fun PlaceholderGrid() {
    LazyVerticalGrid(
        columns = GridCells.Fixed(COLUMNS),
        userScrollEnabled = false,
        contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.s),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
        modifier = Modifier.fillMaxSize().semantics { contentDescription = "Loading people" },
    ) {
        items(PLACEHOLDERS) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(vertical = Spacing.s)) {
                Box(Modifier.size(PeopleSizes.gridFace).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape))
                TextPlaceholder(PeopleSizes.gridFace * 2 / 3, Modifier.padding(top = Spacing.s))
                TextPlaceholder(PeopleSizes.gridFace / 3, Modifier.padding(top = Spacing.xs), height = Spacing.sm)
            }
        }
    }
}

private const val PLACEHOLDERS = 9

/** One overflow entry with its leading icon (design 6.6 menus). */
internal class MenuEntry(val label: String, val icon: ImageVector, val destructive: Boolean = false, val onClick: () -> Unit)

/** The More menu of a People page: 16 dp corners, `surfaceContainer`, 48 dp items with leading icons. */
@Composable
internal fun PeopleMenu(entries: List<MenuEntry>) {
    var open by remember { mutableStateOf(false) }
    Box {
        ToolbarIconButton(ToolbarAction("More options", Icons.Outlined.MoreVert, { open = true }))
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer, shape = GalleryShape.m) {
            for (e in entries) {
                val color = if (e.destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(e.label, color = color) },
                    leadingIcon = { Icon(e.icon, contentDescription = null, tint = if (e.destructive) color else MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = {
                        open = false
                        e.onClick()
                    },
                )
            }
        }
    }
}

/**
 * "Scan now" (owner decision 10): on Android 13+ it first asks for the notification permission (only here, only when
 * tapped), then starts the scan whatever the answer; without the permission the scan still runs, just without a
 * visible notification.
 */
@Composable
internal fun rememberScanNow(start: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val latest by rememberUpdatedState(start)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { latest() }
    return remember(context, ask) {
        {
            val needs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            if (needs) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else latest()
        }
    }
}
