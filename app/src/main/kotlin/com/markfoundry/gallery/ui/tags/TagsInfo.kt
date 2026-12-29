package com.markfoundry.gallery.ui.tags

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.TagSuggester
import com.markfoundry.gallery.domain.Suggested
import com.markfoundry.gallery.domain.Tag
import com.markfoundry.gallery.domain.TagNames
import com.markfoundry.gallery.ui.components.LocalHaptics
import com.markfoundry.gallery.ui.components.dot.AssistChip
import com.markfoundry.gallery.ui.components.dot.InputChip
import com.markfoundry.gallery.ui.components.dot.dotCase
import com.markfoundry.gallery.ui.theme.GalleryShape
import com.markfoundry.gallery.ui.theme.LocalMotion
import com.markfoundry.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The tags part of the Info sheet: the photo's tags as chips (tap one to open its photos, its x takes it off and
 * [onRemoved] offers Undo), "Add tag" (the tag sheet), suggested tags when Smart search is ready (one tap puts one on;
 * never applied by themselves), and the rating and colour label. Everything applies at once and is kept in the app's own
 * database, not in the file. Without [onOpenTag] (a photo in the trash) a tag chip is as it was: tap it to take it off.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagsInfoRow(
    item: MediaItem,
    modifier: Modifier = Modifier,
    onOpenTag: ((Long) -> Unit)? = null,
    onRemoved: ((message: String, undo: suspend () -> Unit) -> Unit)? = null,
) {
    val store = rememberTagStore() ?: return
    val context = LocalContext.current
    val unreadable by store.unreadable.collectAsStateWithLifecycle()
    if (unreadable) {
        InfoLine(Icons.Outlined.Sell) { TagsUnreadable(store) }
        return
    }
    val library by store.flow.collectAsStateWithLifecycle()
    val haptics = LocalHaptics.current
    val motion = LocalMotion.current
    val scope = rememberCoroutineScope()
    val tags = remember(library, item) { library.tagsOf(item) }
    val stars = remember(library, item) { library.starsOf(item) }
    val label = remember(library, item) { library.labelOf(item) }
    var sheet by remember { mutableStateOf(false) }
    // Suggestions come from the vector Smart search already stored for this photo; none while it is off or not indexed.
    val have = remember(tags) { tags.mapTo(HashSet()) { TagNames.key(it.name) } }
    val suggested by produceState(emptyList<Suggested>(), item.id, have) {
        value = withContext(Dispatchers.Default) { TagSuggester.get(context).suggest(item.id, have).orEmpty() }
    }

    Column(modifier.fillMaxWidth().animateContentSize(motion.spatialFast())) {
        if (library.keptCopy) InfoLine(Icons.Outlined.Sell) { TagsKeptCopyNotice(store) }
        InfoLine(Icons.Outlined.Sell) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for (t in tags) {
                    if (onOpenTag == null) {
                        TapToRemoveChip(t) {
                            haptics.perform(HapticFeedbackType.ToggleOff)
                            scope.launch { store.edit { it.removeTags(listOf(item), listOf(t.id)) } }
                        }
                    } else {
                        TagChip(t, onOpen = { onOpenTag(t.id) }, onRemove = {
                            haptics.perform(HapticFeedbackType.ToggleOff)
                            scope.launch {
                                val undo = store.removeWithUndo(item, t.id) ?: return@launch
                                onRemoved?.invoke(TagText.removedFromPhoto(t.name), undo)
                            }
                        })
                    }
                }
                AssistChip(
                    onClick = { sheet = true },
                    label = { Text(dotCase("Add tag")) },
                    leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                    shape = GalleryShape.m,
                    modifier = Modifier.semantics { contentDescription = "Add tag" },
                )
            }
        }
        AnimatedVisibility(
            visible = suggested.isNotEmpty(),
            enter = fadeIn(motion.effects()) + expandVertically(motion.spatial()),
            exit = fadeOut(motion.effects()) + shrinkVertically(motion.spatial()),
        ) {
            Column(Modifier.padding(start = Spacing.l - Spacing.xs + Spacing.icon + Spacing.listItemHorizontal, end = Spacing.l - Spacing.xs)) {
                Text(dotCase("Suggested"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.s), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    for (s in suggested) {
                        AssistChip(
                            onClick = {
                                haptics.perform(HapticFeedbackType.ToggleOn)
                                scope.launch {
                                    val tag = store.edit { it.create(s.name) }?.tag ?: return@launch
                                    store.edit { it.addTags(listOf(item), listOf(tag.id)) }
                                }
                            },
                            label = { Text(dotCase(s.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                            shape = GalleryShape.m,
                            modifier = Modifier.semantics { contentDescription = "Add suggested tag ${s.name}" },
                        )
                    }
                }
            }
        }
        // No icon here: a star in the gutter reads as a sixth star of the rating.
        InfoLine(null) {
            // The star and swatch glyphs start on the text column of the rows above, one swatch under each star (core-14).
            Column(Modifier.offset(x = -STAR_GLYPH_INSET)) {
                StarRating(stars, { n -> scope.launch { store.edit { it.setStars(listOf(item), n) } } }, Modifier.semantics { contentDescription = TagText.ratingSpoken(stars) })
                LabelPicker(label, { n -> scope.launch { store.edit { it.setLabel(listOf(item), n) } } }, spread = false)
            }
        }
    }
    if (sheet) TagSheet(listOf(item)) { sheet = false }
}

/** One row of the Info sheet: a 24 dp icon (or an empty gutter), then [content] (the same gutter as the details rows). */
@Composable
private fun InfoLine(icon: androidx.compose.ui.graphics.vector.ImageVector?, content: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touchTarget)
            .padding(horizontal = Spacing.l - Spacing.xs, vertical = Spacing.xs),
        verticalAlignment = Alignment.Top,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = Spacing.sm).size(Spacing.icon))
        } else {
            Spacer(Modifier.size(Spacing.icon))
        }
        Spacer(Modifier.width(Spacing.listItemHorizontal))
        Column(Modifier.weight(1f)) { content() }
    }
}

/** A tag on the photo: its colour and name; tap opens the tag's photos, the x (a 48 dp target over the chip's end) takes it off. */
@Composable
private fun TagChip(tag: Tag, onOpen: () -> Unit, onRemove: () -> Unit) {
    Box {
        // An assist chip, not an input chip: Material announces a selectable chip as a checkbox, and this one opens something.
        AssistChip(
            onClick = onOpen,
            label = { Text(dotCase(tag.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = if (tag.colour > 0) ({ ColourDot(tag.colour, AssistChipDefaults.IconSize) }) else null,
            // Room for the remove target, which is laid over the end of the chip.
            trailingIcon = { Spacer(Modifier.width(Spacing.touchTarget - Spacing.m)) },
            shape = GalleryShape.m,
            colors = AssistChipDefaults.assistChipColors(labelColor = MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.semantics {
                contentDescription = TagText.tagLabel(tag.name)
                onClick(label = TagText.OPEN_PHOTOS) { onOpen(); true }
            },
        )
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .size(Spacing.touchTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = TagText.REMOVE, onClick = onRemove)
                .semantics { contentDescription = TagText.removeLabel(tag.name) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize))
        }
    }
}

/** A tag on a photo in the trash, as it always was: tapping it takes it off (the close mark says so, and so does TalkBack). */
@Composable
private fun TapToRemoveChip(tag: Tag, onRemove: () -> Unit) {
    InputChip(
        selected = false,
        onClick = onRemove,
        label = { Text(dotCase(tag.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = if (tag.colour > 0) ({ ColourDot(tag.colour, InputChipDefaults.IconSize) }) else null,
        trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(InputChipDefaults.IconSize)) },
        shape = GalleryShape.m,
        modifier = Modifier.semantics { contentDescription = "Tag ${tag.name}. Tap to remove" },
    )
}
