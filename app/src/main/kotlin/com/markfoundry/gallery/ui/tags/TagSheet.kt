package com.markfoundry.gallery.ui.tags

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RemoveCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Holds
import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagChange
import com.markfoundry.gallery.domain.TagLibrary
import com.markfoundry.gallery.domain.TagNames
import com.markfoundry.gallery.domain.TagSheetLogic
import com.markfoundry.gallery.domain.TagUndo
import com.markfoundry.gallery.ui.albums.ThumbRow
import com.markfoundry.gallery.ui.albums.appear
import com.markfoundry.gallery.ui.albums.itemMotion
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.DotHeading
import com.markfoundry.gallery.ui.components.dot.ModalBottomSheet
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.components.dot.monoIfDot
import com.markfoundry.gallery.ui.components.segmentShape
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.LocalUiStyle
import com.markfoundry.gallery.ui.theme.Spacing
import com.markfoundry.gallery.ui.theme.isDot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tags, rating and colour label for one photo or many (the Info sheet's "Add tag", the selection's Tag). Every tap
 * applies at once; a tag row is a check for one photo and, for many, all / some / none ("mixed"): tapping adds it to every
 * photo unless all have it already, then it comes off every photo ([TagSheetLogic]). The field filters the tags and, for a
 * name that is new, offers to create it (and put it on every photo). Deleting a tag is in Utilities > Tags, never here.
 * [onDismiss] says whether anything changed (the selection then ends).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagSheet(items: List<MediaItem>, onDismiss: (changed: Boolean) -> Unit) {
    val store = rememberTagStore() ?: return
    val unreadable by store.unreadable.collectAsStateWithLifecycle()
    if (unreadable) {
        ModalBottomSheet(
            onDismissRequest = { onDismiss(false) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = GalleryShape.sheet,
        ) {
            TagsUnreadable(store, Modifier.navigationBarsPadding().padding(horizontal = Spacing.screenMargin, vertical = Spacing.l))
        }
        return
    }
    val library by store.flow.collectAsStateWithLifecycle()
    val haptics = LocalHaptics.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var changed by remember { mutableStateOf(false) }
    val many = items.size > 1
    // What the photos have is read off the main thread when there are many of them (select all on 50,000 is 50,000 lookups).
    val quick = remember(library, items) { if (items.size <= SYNC_ITEMS) sheetViewOf(library, items) else null }
    val slow by produceState(NO_VIEW, library, items) { if (items.size > SYNC_ITEMS) value = withContext(Dispatchers.Default) { sheetViewOf(library, items) } }
    val view = quick ?: slow
    val states = view.states
    val stars = view.stars
    val label = view.label
    // Fixed while the sheet is open (rows must not jump under a finger): most used first as of opening, new tags on top.
    val usage by produceState(emptyMap<Long, Int>(), store) { value = withContext(Dispatchers.Default) { usageOf(store.library) } }
    var made by remember { mutableStateOf(emptyList<Long>()) }
    val order = remember(library.tags, made, usage) { orderOf(library.tags, usage, made) }
    val needle = TagNames.key(TagNames.clean(query))
    val shown = remember(order, needle) { if (needle.isEmpty()) order else order.filter { TagNames.key(it.name).contains(needle) } }
    val creatable = TagNames.clean(query).isNotEmpty() && library.named(query) == null
    // What each tap did, newest last: Undo takes the last one back as reverse operations on whatever the tags are now.
    val undos = remember { mutableStateListOf<TagUndo>() }

    /** Runs [change] off the main thread and remembers how to take it back. */
    fun apply(change: (TagLibrary) -> TagChange?) {
        changed = true
        scope.launch { store.edit(change)?.undo?.let { undos += it } }
    }

    fun create() {
        val name = query
        query = ""
        changed = true
        haptics.perform(HapticFeedbackType.Confirm)
        scope.launch {
            val tag = store.edit { it.create(name) }?.tag ?: return@launch
            made = made + tag.id
            store.edit { it.addTags(items, listOf(tag.id)) }?.undo?.let { undos += it }
        }
    }

    fun toggle(tag: Tag) {
        val adds = TagSheetLogic.adds(TagSheetLogic.holds(states, tag.id))
        haptics.perform(if (adds) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
        apply { if (adds) it.addTags(items, listOf(tag.id)) else it.removeTags(items, listOf(tag.id)) }
    }

    ModalBottomSheet(
        onDismissRequest = { onDismiss(changed) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = GalleryShape.sheet,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding(),
            contentPadding = PaddingValues(start = Spacing.screenMargin, end = Spacing.screenMargin, bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.groupItemGap),
        ) {
            item(key = "title") {
                Row(Modifier.padding(start = Spacing.xs, bottom = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (LocalUiStyle.current.isDot) {
                            DotHeading("Tags")
                        } else {
                            Text("Tags", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                        }
                        Text(
                            TagText.sheetCount(items.size),
                            style = MaterialTheme.typography.bodyMedium.monoIfDot(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (undos.isNotEmpty()) {
                        TextButton(onClick = {
                            val last = undos.removeAt(undos.lastIndex)
                            scope.launch { store.edit { it.undo(last) } }
                        }) { Text(dotCase("Undo")) }
                    }
                    TextButton(onClick = { onDismiss(changed) }) { Text(dotCase("Done")) }
                }
            }
            item(key = "rating") {
                RatingBlock(stars, label, onStars = { n -> apply { it.setStars(items, n) } }, onLabel = { n -> apply { it.setLabel(items, n) } })
            }
            item(key = "field") {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(TagNames.MAX * 2) },
                    singleLine = true,
                    label = { Text("Find or make a tag") },
                    leadingIcon = { Icon(Icons.Outlined.Sell, contentDescription = null) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (creatable) create() else focus.clearFocus() }),
                    modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.s),
                )
            }
            if (creatable) {
                item(key = "create") {
                    ThumbRow(
                        headline = TagText.createRow(TagNames.clean(query)),
                        shape = segmentShape(0, shown.size + 1),
                        onClick = ::create,
                        leading = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(Spacing.l)) },
                        modifier = itemMotion().appear(),
                    )
                }
            }
            itemsIndexed(shown, key = { _, t -> t.id }) { i, tag ->
                val holds = TagSheetLogic.holds(states, tag.id)
                ThumbRow(
                    headline = tag.name,
                    supporting = TagText.holdsLine(holds, many),
                    shape = segmentShape(i + if (creatable) 1 else 0, shown.size + if (creatable) 1 else 0),
                    onClick = { toggle(tag) },
                    leading = { TagMark(tag.colour) },
                    trailing = { HoldsMark(holds) },
                    modifier = itemMotion().semantics { stateDescription = TagText.holdsState(holds) },
                )
            }
            if (order.isEmpty() && !creatable) {
                item(key = "none") {
                    Text(
                        "Type a name to make your first tag.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.s),
                    )
                }
            } else if (shown.isEmpty() && !creatable) {
                item(key = "nomatch") {
                    Text(
                        "No tag matches “${TagNames.clean(query)}”.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Spacing.xs, vertical = Spacing.s),
                    )
                }
            }
        }
    }
}

/** What the chosen photos have, for the sheet: per tag all or some, the rating and the label (null when they differ). */
private class SheetView(val states: Map<Long, Holds>, val stars: Int?, val label: Int?)

private fun sheetViewOf(library: TagLibrary, items: List<MediaItem>) = SheetView(library.states(items), library.commonStars(items), library.commonLabel(items))

private val NO_VIEW = SheetView(emptyMap(), 0, 0)

/** Up to this many photos the sheet reads its state on the spot; beyond it, off the main thread. */
private const val SYNC_ITEMS = 200

/** How many photos have each tag, whether or not they are in the library now: the order the sheet lists tags in. */
internal fun usageOf(library: TagLibrary): Map<Long, Int> {
    val n = HashMap<Long, Int>()
    for (e in library.entries) for (t in e.tagIds) n.merge(t, 1, Int::plus)
    return n
}

/** Tags made while the sheet was open (newest first), then the rest by use (most first) and name. */
internal fun orderOf(tags: List<Tag>, usage: Map<Long, Int>, made: List<Long>): List<Tag> {
    val fresh = made.asReversed().mapNotNull { id -> tags.firstOrNull { it.id == id } }
    val rest = tags.filter { it.id !in made }
        .sortedWith(compareByDescending<Tag> { usage[it.id] ?: 0 }.thenBy { TagNames.key(it.name) })
    return fresh + rest
}

/** A tag's mark in a list: its colour, or the tag icon when it has none. */
@Composable
internal fun TagMark(colour: Int) {
    Box(Modifier.size(Spacing.l), contentAlignment = Alignment.Center) {
        if (colour > 0) {
            ColourDot(colour, Spacing.m)
        } else {
            Icon(Icons.Outlined.Sell, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** All, some or none of the photos have the tag: a check, a dash or an empty circle (Dot never fills an icon). */
@Composable
private fun HoldsMark(holds: Holds) {
    val dot = LocalUiStyle.current.isDot
    Crossfade(holds, animationSpec = LocalMotion.current.effectsFast(), label = "holds") { h ->
        when (h) {
            Holds.ALL -> Icon(if (dot) Icons.Outlined.CheckCircle else Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Holds.SOME -> Icon(if (dot) Icons.Outlined.RemoveCircleOutline else Icons.Filled.RemoveCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Holds.NONE -> Icon(Icons.Outlined.RadioButtonUnchecked, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The rating stars and the colour label, each with "Mixed" beside its name when many photos disagree. */
@Composable
internal fun RatingBlock(stars: Int?, label: Int?, onStars: (Int) -> Unit, onLabel: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().animateContentSize(LocalMotion.current.spatialFast()).padding(bottom = Spacing.xs)) {
        BlockTitle("Rating", mixed = stars == null)
        StarRating(stars, onStars)
        BlockTitle("Label", mixed = label == null)
        LabelPicker(label, onLabel)
    }
}

@Composable
private fun BlockTitle(title: String, mixed: Boolean) {
    Row(Modifier.padding(start = Spacing.xs, top = Spacing.xs), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (mixed) MixedNote()
    }
}

@Composable
private fun MixedNote() {
    Text(
        TagText.MIXED,
        style = MaterialTheme.typography.labelMedium.monoIfDot(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Clip,
    )
}

