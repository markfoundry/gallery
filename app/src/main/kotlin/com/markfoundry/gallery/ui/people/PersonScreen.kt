package com.markfoundry.gallery.ui.people

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Merge
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.actions.MediaActions
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.ml.FaceRef
import com.markfoundry.gallery.ml.PersonDetail
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.settings.AppSettings
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.ui.albums.RollingCount
import com.markfoundry.gallery.ui.components.SelectionTopBar
import com.markfoundry.gallery.ui.albums.fadeThrough
import com.markfoundry.gallery.ui.components.Banner
import com.markfoundry.gallery.ui.components.BannerAction
import com.markfoundry.gallery.ui.components.BannerTone
import com.markfoundry.gallery.ui.components.BarToolbar
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.MediaGrid
import com.markfoundry.gallery.ui.components.SelectionToolbar
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.dot.AlertDialog
import com.markfoundry.gallery.ui.components.dot.AssistChip
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DotText
import com.markfoundry.gallery.ui.components.dot.DotType
import com.markfoundry.gallery.ui.components.dot.FilledTonalButton
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.PushedTitle
import com.markfoundry.gallery.ui.components.dot.dotBarHairline
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.dot.scrolledBarColor
import com.markfoundry.gallery.ui.components.dotSegmentOutline
import com.markfoundry.gallery.ui.components.forDot
import com.markfoundry.gallery.ui.components.rememberSelectionState
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.components.topBarInsets
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.launch

/**
 * People: person page (design 5.25) and the split half of 5.26. The face (a shared element from the grid cell), the
 * name to rename in place (unnamed people get an "Add name" field that offers a merge for existing names), the count
 * and years, "Review {n} suggestions", then their photos in `MediaGrid` by year. Selecting photos offers "Not {name}"
 * and "Move to another person".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonScreen(
    controller: PeopleController,
    personId: Long,
    focusName: Boolean,
    settings: AppSettings,
    library: List<MediaItem>,
    actions: MediaActions,
    onOpen: (List<MediaItem>, Int) -> Unit,
    onReview: () -> Unit,
    onBack: () -> Unit,
    onGone: (String) -> Unit,
) {
    val motion = LocalMotion.current
    val version by controller.version.collectAsStateWithLifecycle()
    var answered by remember(personId) { mutableStateOf(false) }
    val detail by produceState<PersonDetail?>(null, personId, version) {
        value = controller.person(personId)
        answered = true
    }
    val loaded = detail
    // After the last photo is removed from them, or a chip opened a person who was merged away since: the person is gone,
    // so leave and say why (design 5.25), rather than stay on an empty page. Once, and said once.
    val left = remember(personId) { BooleanArray(1) }
    LaunchedEffect(loaded, answered, version) {
        if (PeopleText.pageLeaves(answered, loaded != null, left[0]) && controller.person(personId) == null) {
            left[0] = true
            onGone(PeopleText.GONE)
        }
    }
    val summary = loaded?.summary
    val photos = remember(loaded, library) {
        val ids = loaded?.photoIds?.toHashSet().orEmpty()
        library.filter { it.id in ids }
    }
    val selection = rememberSelectionState()
    val selecting by remember(selection) { derivedStateOf { selection.active } }
    val grid = rememberLazyGridState()
    val pastHeader by remember(grid) { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
    var editing by rememberSaveable { mutableStateOf(focusName) }
    var coverMode by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var pickFor by remember { mutableStateOf<Pick?>(null) }
    val name = summary?.name
    val title = PeopleText.displayName(name)
    val toolbarKey = remember { Any() }

    BackHandler(enabled = selecting) { selection.clear() }
    BackHandler(enabled = !selecting && coverMode) { coverMode = false }
    BackHandler(enabled = !selecting && !coverMode && editing && name != null) { editing = false }

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        AnimatedContent(selecting, transitionSpec = { motion.fadeThrough() }, label = "personBar") { on ->
            if (on) {
                SelectionTopBar(selection, photos)
            } else {
                TopAppBar(
                    modifier = Modifier.dotBarHairline { if (pastHeader) 1f else 0f },
                    windowInsets = topBarInsets(),
                    title = {
                        // The name joins the bar once the header has scrolled away.
                        AnimatedVisibility(pastHeader, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
                            if (LocalUiStyle.current.isDot) PushedTitle(title) else Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    navigationIcon = { ToolbarIconButton(ToolbarAction("Back", Icons.AutoMirrored.Outlined.ArrowBack, onBack)) },
                    actions = {
                        PeopleMenu(
                            listOf(
                                MenuEntry("Rename", Icons.Outlined.Edit) { editing = true },
                                MenuEntry("Change cover photo", Icons.Outlined.Wallpaper) { coverMode = true },
                                MenuEntry("Merge with…", Icons.Outlined.Merge) { pickFor = Pick.MERGE },
                                MenuEntry("Hide person", Icons.Outlined.VisibilityOff) {
                                    controller.setHidden(personId, true)
                                    onBack()
                                },
                                MenuEntry("Remove person", Icons.Outlined.PersonOff) { confirmRemove = true },
                            ),
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = if (pastHeader) scrolledBarColor(MaterialTheme.colorScheme.surfaceContainer) else Color.Transparent,
                    ),
                )
            }
        }
        MediaGrid(
            items = photos,
            settings = settings.copy(grouping = Granularity.YEAR),
            onOpen = { i ->
                if (coverMode) {
                    loaded?.faceIdByPhoto?.get(photos[i].id)?.let { controller.setCover(personId, it) }
                    coverMode = false
                } else {
                    onOpen(photos, i)
                }
            },
            selection = selection,
            state = grid,
            fastScroll = photos.size > FAST_SCROLL_FROM,
            topContent = {
                PersonHeader(
                    controller, personId, loaded, photos,
                    editing = editing || (loaded != null && name == null),
                    autoFocus = editing,
                    onEdited = { editing = false },
                    onRename = { editing = true },
                    onCancelEdit = if (name != null) ({ editing = false }) else null,
                    onCover = { coverMode = true },
                    coverMode = coverMode,
                    onCancelCover = { coverMode = false },
                    onReview = onReview,
                )
            },
            modifier = Modifier.weight(1f),
        )
    }

    // Design 5.26 split: "Not {name}" first, then "Move to another person", then Share.
    BarToolbar(toolbarKey, visible = selecting) {
        SelectionToolbar(
            primary = ToolbarAction(PeopleText.notThis(name), Icons.Outlined.PersonRemove, {
                controller.notThisPerson(personId, selection.ids, name)
                selection.clear()
            }),
            actions = listOf(
                ToolbarAction("Move to another person", Icons.AutoMirrored.Outlined.DriveFileMove, { pickFor = Pick.MOVE }),
                ToolbarAction("Share", Icons.Outlined.Share, { actions.share(selection.selected(photos), settings.stripLocationOnShare) }),
            ),
        )
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove this person?") },
            text = { Text("Photos stay. Only the grouping is deleted.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    controller.removePerson(personId)
                    onBack()
                }) { Text(dotCase("Remove")) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(dotCase("Cancel")) } },
        )
    }

    pickFor?.let { pick ->
        PersonPicker(
            controller,
            excluding = personId,
            offerNew = pick == Pick.MOVE,
            title = if (pick == Pick.MOVE) "Move to another person" else "Merge with",
            onDismiss = { pickFor = null },
            onPick = { target ->
                pickFor = null
                if (pick == Pick.MOVE) {
                    controller.moveToPerson(personId, selection.ids, target?.id, target?.name)
                    selection.clear()
                } else if (target != null) {
                    // This page's person keeps its id (and takes the other's name if it has none), so the page stays.
                    controller.merge(personId, listOf(target.id), name ?: target.name)
                }
            },
        )
    }
}

private enum class Pick { MERGE, MOVE }

/** A grid this long gets the fast scroller; a short person page does not need it. */
private const val FAST_SCROLL_FROM = 60

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonHeader(
    controller: PeopleController,
    personId: Long,
    detail: PersonDetail?,
    photos: List<MediaItem>,
    editing: Boolean,
    autoFocus: Boolean,
    onEdited: () -> Unit,
    onRename: () -> Unit,
    onCancelEdit: (() -> Unit)?,
    onCover: () -> Unit,
    coverMode: Boolean,
    onCancelCover: () -> Unit,
    onReview: () -> Unit,
) {
    val motion = LocalMotion.current
    val dot = LocalUiStyle.current.isDot
    val s = detail?.summary
    val face by produceState<FaceRef?>(null, s?.coverFaceId) { value = s?.coverFaceId?.let { controller.face(it) } }
    val years = remember(photos) { PeopleText.years(photos.map { it.takenMs }) }
    Column(
        Modifier.fillMaxWidth().padding(start = Spacing.screenMargin, end = Spacing.screenMargin, top = Spacing.xs, bottom = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
            FaceAvatar(
                face, PeopleSizes.headerFace,
                Modifier
                    .sharedFace(personId)
                    .clip(CircleShape)
                    .clickable(onClickLabel = "Change cover photo", role = Role.Button, onClick = onCover),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                if (s == null) {
                    TextPlaceholder(PeopleSizes.headerFace, height = Spacing.l)
                    TextPlaceholder(PeopleSizes.listFace * 2)
                } else {
                    AnimatedContent(editing, transitionSpec = { motion.fadeThrough() }, label = "name") { edit ->
                        if (edit) {
                            NameField(controller, s, autoFocus = autoFocus, onDone = onEdited, onCancel = onCancelEdit)
                        } else if (dot) {
                            // The 48 dp Rename target is the Box; the dots inside it carry the heading and the spoken name.
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .clickable(onClickLabel = "Rename", role = Role.Button, onClick = onRename)
                                    .heightIn(min = Spacing.touchTarget)
                                    .wrapContentHeight(),
                            ) {
                                DotText(s.name.orEmpty(), DotType.title, spoken = s.name.orEmpty(), heading = true, fallback = MaterialTheme.typography.headlineSmall)
                            }
                        } else {
                            Text(
                                s.name.orEmpty(),
                                style = MaterialTheme.typography.headlineSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                // A 48 dp target (design 8) that says it is a button.
                                modifier = Modifier
                                    .clip(GalleryShape.s)
                                    .clickable(onClickLabel = "Rename", role = Role.Button, onClick = onRename)
                                    .heightIn(min = Spacing.touchTarget)
                                    .wrapContentHeight()
                                    .semantics { heading() },
                            )
                        }
                    }
                    RollingCount(s.photoCount) { n ->
                        Text(dotCase(PeopleText.photos(n)), style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum").monoIfDot())
                    }
                    years?.let { Text(dotCase(it), style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        val reviews = detail?.suggestionCount ?: 0
        AnimatedVisibility(reviews > 0, enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()), exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial())) {
            FilledTonalButton(onClick = onReview, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                Icon(Icons.Outlined.PersonSearch, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Text(dotCase(PeopleText.review(reviews)), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
            }
        }
        AnimatedVisibility(coverMode, enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()), exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial())) {
            Banner(
                "Choose a photo for the cover",
                icon = Icons.Outlined.Wallpaper,
                tone = BannerTone.NEUTRAL,
                actions = listOf(BannerAction("Cancel", onCancelCover)),
            )
        }
    }
}

/**
 * "Add name" and Rename (design 5.25): a field labelled "Name". Existing names that contain what is typed are offered
 * as "Merge with {name}"; Done with a name that already exists asks for that merge instead of making a duplicate.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NameField(controller: PeopleController, s: PersonSummary, autoFocus: Boolean, onDone: () -> Unit, onCancel: (() -> Unit)?) {
    var text by rememberSaveable(s.id) { mutableStateOf(s.name.orEmpty()) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val named by produceState(emptyList<PersonSummary>(), s.id) { value = controller.namedPeople() }
    val offers = remember(text, named) { NameMatch.suggestions(text, named, s.id) }
    val clash = remember(text, named) { NameMatch.clash(text, named, s.id) }
    LaunchedEffect(autoFocus) { if (autoFocus) focus.requestFocus() }

    fun save() {
        val n = NameMatch.normalized(text)
        if (n == null || n == s.name) {
            onDone()
            return
        }
        scope.launch {
            // Checked again against the store, in case a name was added since the list was read.
            if (clash == null && controller.findByName(n, excluding = s.id) == null) {
                controller.rename(s.id, n)
                onDone()
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Name") },
            placeholder = { Text("Add name") },
            singleLine = true,
            supportingText = clash?.let { c -> { Text("There is already someone called ${c.name}. Merge with them instead.") } },
            trailingIcon = onCancel?.let { cancel -> { ToolbarIconButton(ToolbarAction("Cancel rename", Icons.Outlined.Close, cancel)) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
            for (m in offers) {
                val face by produceState<FaceRef?>(null, m.coverFaceId) { value = m.coverFaceId?.let { controller.face(it) } }
                AssistChip(
                    onClick = {
                        controller.merge(s.id, listOf(m.id), m.name)
                        onDone()
                    },
                    label = { Text("Merge with ${m.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { FaceCrop(face, PeopleSizes.chipFace, CircleShape) },
                    shape = GalleryShape.m,
                )
            }
        }
    }
}

/**
 * Picks a person to merge with or move photos to (design 5.26), as a modal sheet: faces, names and counts, with
 * "New person" first when [offerNew].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonPicker(
    controller: PeopleController,
    excluding: Long,
    offerNew: Boolean,
    title: String,
    onDismiss: () -> Unit,
    onPick: (PersonSummary?) -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val people = state.people.orEmpty().filter { it.id != excluding }
    val dot = LocalUiStyle.current.isDot
    // The rows are one group: "New person" first when offered, then everyone (Dot outlines them as a group).
    val first = if (offerNew) 1 else 0
    val rows = people.size + first
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = people.size < PICKER_SCROLLS_FROM),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
    ) {
        val titleModifier = Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s)
        if (dot) {
            DotHeading(title, titleModifier)
        } else {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = titleModifier.semantics { heading() })
        }
        LazyColumn(
            Modifier.navigationBarsPadding().padding(bottom = Spacing.m),
            contentPadding = if (dot) PaddingValues(horizontal = Spacing.screenMargin) else PaddingValues(),
            verticalArrangement = if (dot) Arrangement.spacedBy(Spacing.groupItemGap) else Arrangement.Top,
        ) {
            if (offerNew) {
                item(key = "new") {
                    PickerRow(null, "New person", null, Icons.Outlined.PersonAdd, segmentShape(0, rows)) { onPick(null) }
                }
            }
            itemsIndexed(people, key = { _, p -> p.id }) { i, p ->
                val face by produceState<FaceRef?>(null, p.coverFaceId) { value = p.coverFaceId?.let { controller.face(it) } }
                PickerRow(face, PeopleText.displayName(p.name), PeopleText.photos(p.photoCount), null, segmentShape(i + first, rows)) { onPick(p) }
            }
        }
    }
}

private const val PICKER_SCROLLS_FROM = 6

/** One row of the picker: a face (or the "New person" well), a name and a count. Dot: a row of an outlined group ([shape] places it). */
@Composable
private fun PickerRow(face: FaceRef?, title: String, subtitle: String?, icon: ImageVector?, shape: Shape, onClick: () -> Unit) {
    if (LocalUiStyle.current.isDot) {
        Surface(onClick = onClick, shape = shape.forDot(), color = Color.Transparent, modifier = Modifier.fillMaxWidth().dotSegmentOutline(shape)) {
            PickerRowContent(face, title, subtitle, icon, Modifier.fillMaxWidth().padding(horizontal = Spacing.listItemHorizontal, vertical = Spacing.listItemVertical))
        }
    } else {
        PickerRowContent(face, title, subtitle, icon, Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = Spacing.l, vertical = Spacing.s))
    }
}

@Composable
private fun PickerRowContent(face: FaceRef?, title: String, subtitle: String?, icon: ImageVector?, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.m)) {
        if (icon != null) {
            IconWell(icon)
        } else {
            FaceCrop(face, PeopleSizes.listFace, CircleShape)
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (icon != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = if (icon != null) Modifier.dotCue() else Modifier,
            )
            if (subtitle != null) Text(dotCase(subtitle), style = MaterialTheme.typography.bodyMedium.monoIfDot(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
