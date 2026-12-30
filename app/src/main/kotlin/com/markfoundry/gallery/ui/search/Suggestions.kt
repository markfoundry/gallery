package com.markfoundry.gallery.ui.search

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.markfoundry.gallery.domain.DateFilter
import com.markfoundry.gallery.domain.DatePreset
import com.markfoundry.gallery.domain.FolderRef
import com.markfoundry.gallery.domain.SearchFilters
import com.markfoundry.gallery.domain.SizeFormat
import com.markfoundry.gallery.domain.TagRef
import com.markfoundry.gallery.domain.Suggestion
import com.markfoundry.gallery.ml.PersonSummary
import com.markfoundry.gallery.ui.albums.CheckChip
import com.markfoundry.gallery.ui.albums.OrganizeSizes
import com.markfoundry.gallery.ui.albums.barClearance
import com.markfoundry.gallery.ui.albums.bleedHorizontally
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.IconWell
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.AssistChip
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.DropdownMenu
import com.markfoundry.gallery.ui.components.dot.containerFill
import com.markfoundry.gallery.ui.components.dot.containerShape
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.dotOutlined
import com.markfoundry.gallery.ui.people.PeopleText
import com.markfoundry.gallery.ui.components.SegmentedListItem
import com.markfoundry.gallery.ui.components.ToolbarAction
import com.markfoundry.gallery.ui.components.ToolbarIconButton
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalLookTokens
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.delay

/** At most this many recent searches and folder chips (design 5.21). */
private const val MAX_FOLDER_CHIPS = 6
private const val MAX_YEAR_CHIPS = 3
private const val MAX_TAG_CHIPS = 10

/** Sections stagger in this far apart, on the first show only (design 5.21). */
private const val STAGGER_MS = 30L

/** Sections after this many start together, so a long start screen is never slow to fill. */
private const val STAGGER_MAX_STEPS = 5

/** How long section [index] waits before it fades in on the first show. */
internal fun staggerDelayMs(index: Int): Long = index.coerceIn(0, STAGGER_MAX_STEPS) * STAGGER_MS

/**
 * The Search start (design 5.21): Recent (when searches are remembered), the People card while People is off (or
 * [peopleRow], People's own row, while it is on and has people), Dates ("This month", "On this day", the last three
 * years with photos) and Folders (the six largest). A section with nothing to show is left out: no empty headings.
 * Places need data the app does not have yet.
 */
@Composable
internal fun StartSections(
    state: LazyListState,
    recent: List<String>,
    showPeopleCard: Boolean,
    years: List<Int>,
    folders: List<FolderRef>,
    onRecent: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecent: () -> Unit,
    onSetUpPeople: () -> Unit,
    onDismissPeople: () -> Unit,
    onDate: (DateFilter) -> Unit,
    onFolder: (FolderRef) -> Unit,
    stagger: Boolean = true,
    onStaggered: () -> Unit = {},
    peopleRow: (@Composable () -> Unit)? = null,
    smartHint: (@Composable () -> Unit)? = null,
    tags: List<TagRef> = emptyList(),
    onTag: (TagRef) -> Unit = {},
) {
    val dates = remember(years) { listOf(DateFilter.Preset(DatePreset.THIS_MONTH), DateFilter.OnThisDay) + years.take(MAX_YEAR_CHIPS).map { DateFilter.Year(it) } }
    val bigFolders = remember(folders) { folders.sortedByDescending { it.count }.take(MAX_FOLDER_CHIPS) }
    // The caller keeps whether the start screen has been seen, so coming back to it does not replay the stagger.
    LaunchedEffect(Unit) {
        if (stagger) {
            delay(staggerDelayMs(STAGGER_MAX_STEPS) + STAGGER_MS)
            onStaggered()
        }
    }
    val sections = buildList<Pair<String, @Composable () -> Unit>> {
        if (recent.isNotEmpty()) add("recent" to {
            Section("Recent", action = "Clear", onAction = onClearRecent) {
                FlowRow(
                    // Removing a search lets the chips close up instead of jumping.
                    Modifier.animateContentSize(LocalMotion.current.spatial(IntSize.VisibilityThreshold)),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s),
                ) {
                    for (q in recent) RecentChip(q, onClick = { onRecent(q) }, onRemove = { onRemoveRecent(q) })
                }
            }
        })
        if (showPeopleCard) add("people" to { PeopleCard(onSetUpPeople, onDismissPeople) })
        // People (people3): the row of faces while People is on.
        if (peopleRow != null) add("peopleRow" to peopleRow)
        // Smart search's one-line hint, only while it has something to say (off, no model files, first index running).
        if (smartHint != null) add("smartHint" to smartHint)
        // With no photos yet there are no dates to offer.
        if (years.isNotEmpty()) add("dates" to {
            Section("Dates") {
                ChipScroller {
                    dates.forEachIndexed { i, d ->
                        AssistChip(
                            onClick = { onDate(d) },
                            label = { Text(dotCase(d.label)) },
                            leadingIcon = if (i == 0) ({ Icon(Icons.Outlined.CalendarMonth, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) }) else null,
                            shape = GalleryShape.m,
                        )
                    }
                }
            }
        })
        // Tags (12-25): the most used, one tap filters (and #tag in the field does the same).
        if (tags.isNotEmpty()) add("tags" to {
            Section("Tags") {
                ChipScroller {
                    for (t in tags.take(MAX_TAG_CHIPS)) {
                        AssistChip(
                            onClick = { onTag(t) },
                            label = { Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Outlined.Sell, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                            shape = GalleryShape.m,
                            modifier = Modifier.semantics { contentDescription = "Tag ${t.name}, ${SizeFormat.items(t.count)}" },
                        )
                    }
                }
            }
        })
        if (bigFolders.isNotEmpty()) add("folders" to {
            Section("Folders") {
                ChipScroller {
                    for (f in bigFolders) {
                        AssistChip(
                            onClick = { onFolder(f) },
                            label = { Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            // albums3: an album the user made shows the album icon and says so.
                            leadingIcon = { Icon(if (f.virtual) Icons.Outlined.PhotoAlbum else Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                            shape = GalleryShape.m,
                            modifier = Modifier.semantics { contentDescription = "${f.name}, ${if (f.virtual) "album" else "folder"}, ${SizeFormat.items(f.count)}" },
                        )
                    }
                }
            }
        })
    }
    LazyColumn(
        state = state,
        contentPadding = PaddingValues(top = Spacing.xs, bottom = barClearance() + Spacing.m),
        verticalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        itemsIndexed(sections, key = { _, s -> s.first }) { i, (_, content) ->
            Box(itemMotion().staggerIn(i, run = stagger)) { content() }
        }
    }
}

/** Fades and lifts an item in, [index] x 30 ms after the first frame; nothing under reduced motion or after the first show. */
@Composable
private fun Modifier.staggerIn(index: Int, run: Boolean): Modifier {
    val motion = LocalMotion.current
    val progress = remember { Animatable(if (run && !motion.reduced) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (progress.value < 1f) {
            delay(staggerDelayMs(index))
            progress.animateTo(1f, motion.effectsSlow())
        }
    }
    return graphicsLayer {
        alpha = progress.value
        translationY = (1f - progress.value) * Spacing.s.toPx()
    }
}

/** A section label (labelLarge, a heading) with an optional text button, over its content (design 5.21). */
@Composable
private fun Section(title: String, action: String? = null, onAction: () -> Unit = {}, content: @Composable () -> Unit) {
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = Spacing.touchTarget).padding(start = Spacing.screenMargin + Spacing.xs, end = Spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (LocalUiStyle.current.isDot) {
                DotHeading(title, Modifier.weight(1f))
            } else {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
            }
            if (action != null) TextButton(onClick = onAction) { Text(dotCase(action)) }
        }
        Box(Modifier.padding(horizontal = Spacing.screenMargin)) { content() }
    }
}

/** A row of chips that scrolls sideways and reaches the screen edges. */
@Composable
private fun ChipScroller(content: @Composable () -> Unit) {
    Row(
        Modifier.bleedHorizontally(Spacing.screenMargin).horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) { content() }
}

/** A recent search: tap runs it, long press offers "Remove" (design 5.21). Looks like an assist chip with a clock. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentChip(query: String, onClick: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val haptics = LocalHaptics.current
    val openMenu = {
        haptics.perform(HapticFeedbackType.LongPress)
        menu = true
    }
    val interaction = remember { MutableInteractionSource() }
    val dot = LocalUiStyle.current.isDot
    Box {
        Row(
            Modifier
                .heightIn(min = LocalLookTokens.current.chipHeight)
                // Dot: a capsule with the interactive outline (DESIGN-DOT risk 5), its ripple cut to the capsule.
                .then(
                    if (dot) {
                        Modifier.border(OrganizeSizes.hairline, MaterialTheme.colorScheme.outline, CircleShape).clip(CircleShape)
                    } else {
                        Modifier.border(OrganizeSizes.hairline, MaterialTheme.colorScheme.outlineVariant, GalleryShape.m)
                    },
                )
                .combinedClickable(interaction, ripple(), role = Role.Button, onClick = onClick, onLongClick = openMenu, onLongClickLabel = "Remove", hapticFeedbackEnabled = false)
                .padding(horizontal = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.s),
        ) {
            Icon(Icons.Outlined.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(AssistChipDefaults.IconSize))
            Text(query, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Remove") }, onClick = {
                menu = false
                onRemove()
            })
        }
    }
}

/** Shown once while People is off, until closed for good (design 5.21). Never shows a face. */
@Composable
private fun PeopleCard(onSetUp: () -> Unit, onClose: () -> Unit) {
    SearchSetupCard(Icons.Outlined.Face, PeopleCardText.SENTENCE, PeopleCardText.ACTION, onSetUp, onClose)
}

/** The words of the People card: grouping by names the user gives, never finding or knowing who someone is. */
internal object PeopleCardText {
    const val SENTENCE = "Group photos by the people you name"
    const val ACTION = "Set up People"
}

/**
 * The one layout of the set-up cards on the Search start (People, Smart search): an icon, the sentence, the action under it
 * and a close button. Dot: an outlined container with no fill; titleSmall is mono there, so the sentence is bodyLarge.
 */
@Composable
internal fun SearchSetupCard(icon: ImageVector, sentence: String, action: String, onAction: () -> Unit, onClose: () -> Unit) {
    val style = if (LocalUiStyle.current.isDot) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleSmall
    Surface(
        color = containerFill(MaterialTheme.colorScheme.surfaceContainer),
        shape = containerShape(GalleryShape.l),
        modifier = Modifier.padding(horizontal = Spacing.screenMargin).fillMaxWidth().dotOutlined(),
    ) {
        Row(Modifier.padding(start = Spacing.m, top = Spacing.sm, bottom = Spacing.xs), verticalAlignment = Alignment.Top) {
            IconWell(icon, Modifier.padding(top = Spacing.xs))
            Column(Modifier.weight(1f).padding(start = Spacing.sm, top = Spacing.xs)) {
                Text(sentence, style = style)
                TextButton(onClick = onAction, contentPadding = PaddingValues(0.dp)) { Text(dotCase(action)) }
            }
            ToolbarIconButton(ToolbarAction("Close", Icons.Outlined.Close, onClose))
        }
    }
}

/** The type chips under the bar on the start screen: a multi-select (design 5.21). */
@Composable
internal fun TypeChips(filters: SearchFilters, onFilters: (SearchFilters) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.screenMargin, vertical = Spacing.s),
        horizontalArrangement = Arrangement.spacedBy(Spacing.s),
    ) {
        for (kind in SearchFilters.typeChips) {
            CheckChip(kind in filters.kinds, onClick = { onFilters(filters.toggle(kind)) }, label = kind.label)
        }
    }
}

/**
 * While typing (design 5.22): up to six rows, each saying what it is ("Coorg trip, folder, 214"). With nothing to
 * suggest, one row runs the text as typed. [smartRow], under People's names: "Photos that look like ..." (ml/smart).
 */
@Composable
internal fun SuggestionList(
    text: String,
    suggestions: List<Suggestion>,
    onPick: (Suggestion) -> Unit,
    onSearch: () -> Unit,
    people: List<PersonSummary> = emptyList(),
    onPerson: (Long) -> Unit = {},
    smartRow: String? = null,
    onSmart: () -> Unit = {},
) {
    val rows: List<Pair<Suggestion?, String>> = suggestions.map { it to "${it.kind} · ${SizeFormat.items(it.count)}" }
        .ifEmpty { if (people.isEmpty()) listOf(null to "Search file names, folders and dates") else emptyList() }
    val smartRows = listOfNotNull(smartRow)
    val total = people.size + smartRows.size + rows.size
    LazyColumn(
        contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, top = Spacing.s, bottom = barClearance() + Spacing.m),
        verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
    ) {
        // People (people3): names that match come first and open the person's page.
        itemsIndexed(people, key = { _, p -> "person:${p.id}" }) { i, p ->
            SegmentedListItem(
                headline = p.name.orEmpty(),
                supporting = "Person · ${PeopleText.photos(p.photoCount)}",
                icon = Icons.Outlined.Face,
                shape = segmentShape(i, total),
                onClick = { onPerson(p.id) },
                modifier = itemMotion().semantics(mergeDescendants = true) { contentDescription = "${p.name}, person, ${PeopleText.photos(p.photoCount)}" },
            )
        }
        itemsIndexed(smartRows, key = { _, _ -> "smart" }) { j, label ->
            SegmentedListItem(
                headline = label,
                supporting = "Smart search · by what is in the photo",
                icon = Icons.Outlined.ImageSearch,
                shape = segmentShape(people.size + j, total),
                onClick = onSmart,
                modifier = itemMotion().semantics(mergeDescendants = true) { contentDescription = "$label, Smart search" },
            )
        }
        val keys = uniqueSuggestionKeys(rows.map { it.first })
        itemsIndexed(rows, key = { i, _ -> keys[i] }) { j, (s, supporting) ->
            val i = j + people.size + smartRows.size
            SegmentedListItem(
                headline = s?.label ?: "Search for “${text.trim()}”",
                supporting = supporting,
                icon = when (s) {
                    is Suggestion.Folder -> if (s.virtual) Icons.Outlined.PhotoAlbum else Icons.Outlined.Folder
                    is Suggestion.Date -> Icons.Outlined.CalendarMonth
                    is Suggestion.FileName -> Icons.Outlined.Description
                    is Suggestion.Tag -> Icons.Outlined.Sell
                    null -> Icons.Outlined.Search
                },
                shape = segmentShape(i, total),
                onClick = { if (s != null) onPick(s) else onSearch() },
                modifier = itemMotion().semantics(mergeDescendants = true) {
                    contentDescription = if (s == null) "Search for ${text.trim()}" else "${s.label}, ${s.kind.lowercase()}, ${SizeFormat.count(s.count)}"
                },
            )
        }
    }
}

/**
 * One key per suggestion row for the lazy list. Two folders can share a name ("Snapchat" in DCIM and in Pictures), so the
 * label is not a key: the folder's own key is, and a repeat of any key gets a counter so the list can never throw
 * "Key was already used" while the user types.
 */
internal fun uniqueSuggestionKeys(rows: List<Suggestion?>): List<String> {
    val seen = HashMap<String, Int>()
    return rows.mapIndexed { i, s ->
        val base = when (s) {
            is Suggestion.Folder -> "folder:${s.key}"
            is Suggestion.Date -> "date:${s.filter.label}"
            is Suggestion.FileName -> "file:${s.text}"
            is Suggestion.Tag -> "tag:${s.label}"
            null -> "run"
        }
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        if (n == 1) base else "$base#$n@$i"
    }
}
